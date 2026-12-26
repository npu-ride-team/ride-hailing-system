package cn.npu.ride;

import cn.npu.ride.AuthService.User;
import com.rh.common.time.Times;
import com.rh.dispatch.infra.persistence.OnlineDurationRepository;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static cn.npu.ride.ApiError.require;

/** 读取 IF-15 订单、报价与账单快照。权限和时间限制对列表、详情使用同一条查询。 */
@Service
@Transactional(readOnly = true)
public class OrderHistoryService {
    private static final Set<String> ACTIVE = Set.of("WAITING", "ACCEPTED", "PICKING_UP", "ARRIVED", "IN_PROGRESS");
    private static final Set<String> COMPLETED = Set.of("FINISHED", "PAYMENT_REQUESTED", "PAID");
    private static final String QUERY = """
            SELECT o.id, o.city, o.origin_name, o.destination_name, o.status, o.created_at, o.version,
                   o.passenger_id, o.driver_id, p.username passenger_name, d.username driver_name,
                   ps.display_name AS rider_display,ds.display_name AS driver_display,ds.plate_no,ds.vehicle_type,ds.vehicle_info,
                   fare.vehicle_type AS service_type,
                   (SELECT COUNT(*) FROM money_refunds r WHERE r.order_id=o.id AND r.status='PENDING') pending_refunds,
                   o.distance_km, o.amount, q.amount quote_amount, b.id bill_id, b.amount bill_amount,
                   b.distance_km actual_km, b.duration_minutes actual_minutes, pay.status payment_status,
                   CASE WHEN pay.status='SUCCESS' THEN pay.amount END paid_amount,
                   (SELECT COALESCE(SUM(r.amount),0) FROM money_refunds r
                      WHERE r.order_id=o.id AND r.status='SUCCESS') refunded_amount
              FROM ride_orders o
              JOIN ride_users p ON p.id=o.passenger_id
              LEFT JOIN ride_users d ON d.id=o.driver_id
              LEFT JOIN ride_parties ps ON ps.order_id=o.id AND ps.party='PASSENGER'
              LEFT JOIN ride_parties ds ON ds.order_id=o.id AND ds.party='DRIVER'
              LEFT JOIN fare_order_quotes oq ON oq.order_id=o.id
              LEFT JOIN fare_bills b ON b.order_id=o.id
              LEFT JOIN fare_quotes q ON q.id=COALESCE(oq.quote_id,b.quote_id)
              LEFT JOIN fare_rules fare ON fare.id=q.rule_id
              LEFT JOIN money_payments pay ON pay.id=(
                  SELECT m.id FROM money_payments m WHERE m.order_id=o.id
                  ORDER BY CASE m.status WHEN 'SUCCESS' THEN 0 WHEN 'UNKNOWN' THEN 1
                           WHEN 'PENDING' THEN 2 ELSE 3 END, m.created_at DESC, m.id DESC LIMIT 1)
             WHERE (o.created_at>=:earliest OR o.status NOT IN ('PAID','CANCELLED')) AND o.created_at<=:now
            """;

    public record Row(String id, String createdAt, long version, String status, String city,
                      String origin, String destination, String passenger, String driver,
                      BigDecimal distanceKm, BigDecimal amount, BigDecimal quoteAmount,
                      String billId, BigDecimal billAmount, BigDecimal actualKm, BigDecimal actualMinutes,
                      String paymentStatus, BigDecimal paidAmount, BigDecimal refundedAmount,
                      String plate, String vehicleType, String vehicleInfo, String serviceType, boolean pendingRefund) {}
    public record Page(List<Row> items, String nextBeforeId) {}
    public record Event(String action, String createdAt) {}
    public record Cancellation(String actorRole, String priorStatus, String reason) {}
    public record Detail(Row order, List<Event> events, Cancellation cancellation, boolean canCancel) {}
    public record Today(long acceptedCount, BigDecimal income, BigDecimal refunds,
                        BigDecimal netIncome, long onlineSeconds) {}

    private final NamedParameterJdbcTemplate db;
    private final Clock clock;
    private final OnlineDurationRepository durations;

    public OrderHistoryService(NamedParameterJdbcTemplate db, Clock clock, OnlineDurationRepository durations) {
        this.db = db;
        this.clock = clock;
        this.durations = durations;
    }

    public Page list(User user, String status, LocalDate from, LocalDate to, String passenger,
                     Long orderId, Long beforeId, int limit) {
        return search(user,status,from,to,passenger,orderId,beforeId,limit,null,null);
    }

    /** 以北京时间的自然月计算，跨闰年时不能直接减365天。只对已支付和已取消的历史单设限。 */
    public static Instant cutoff(Instant now) {
        return now.atZone(Times.ZONE).minusMonths(12).toInstant();
    }

    public static void validateFilters(Long orderId, LocalDate from, LocalDate to) {
        require(orderId == null || orderId > 0, 400, "订单编号应为正整数");
        require(from == null || to == null || !from.isAfter(to), 400, "开始日期不能晚于结束日期");
        require((from == null || from.getYear() >= 1000 && from.getYear() <= 9998)
                && (to == null || to.getYear() >= 1000 && to.getYear() <= 9998), 400, "日期超出可查询范围");
    }

    public Page search(User user,String status,LocalDate from,LocalDate to,String passenger,
                       Long orderId,Long beforeId,int limit,Long participant,String contact) {
        require(limit >= 1 && limit <= 100, 400, "每页应为 1–100 条");
        validateFilters(orderId, from, to);
        require(beforeId == null || beforeId > 0, 400, "翻页参数无效");

        Instant now = clock.instant();
        var args = new MapSqlParameterSource()
                .addValue("earliest", Timestamp.from("ADMIN".equals(user.role()) ? Instant.EPOCH : cutoff(now)))
                .addValue("now", Timestamp.from(now))
                .addValue("userId", user.id());
        var sql = new StringBuilder(QUERY);
        switch (user.role()) {
            case "PASSENGER" -> sql.append(" AND o.passenger_id=:userId");
            case "DRIVER" -> sql.append(" AND o.driver_id=:userId");
            case "ADMIN" -> { }
            default -> throw new ApiError.Failure(403, "无权查询订单");
        }
        if (passenger != null && !passenger.isBlank()) {
            AuthService.role(user, "ADMIN");
            require(passenger.length() <= 40, 400, "乘客账号最长 40 位");
            sql.append(" AND p.username=:passenger");
            args.addValue("passenger", passenger.trim());
        }
        if (participant!=null) {
            AuthService.role(user,"ADMIN");
            sql.append(" AND (o.driver_id=:participant OR o.passenger_id=:participant)");
            args.addValue("participant",participant);
        }
        if (contact!=null && !contact.isBlank()) {
            AuthService.role(user,"ADMIN");
            require(contact.length()<=40,400,"搜索内容最多40字");
            sql.append("""
                    AND (LOCATE(:contact,ps.display_name)>0 OR LOCATE(:contact,ds.display_name)>0
                    OR LOCATE(:contact,p.username)>0 OR LOCATE(:contact,d.username)>0
                    OR EXISTS(SELECT 1 FROM ride_identity i WHERE (i.user_id=o.passenger_id OR i.user_id=o.driver_id)
                    AND (LOCATE(:contact,i.phone)>0 OR LOCATE(:contact,i.real_name)>0)))
                    """.indent(1));
            args.addValue("contact",contact.strip());
        }
        // 退款是资金事实，不能覆盖行程的 PAID 状态。与详情共用同一组已付、已退和待处理金额。
        String refundFilter = switch (status) {
            case "REFUND_PENDING" -> "pending_refunds > 0";
            case "PARTIAL_REFUND" -> "pending_refunds = 0 AND refunded_amount > 0 AND refunded_amount < paid_amount";
            case "FULL_REFUND" -> "pending_refunds = 0 AND refunded_amount > 0 AND refunded_amount = paid_amount";
            default -> null;
        };
        if (refundFilter == null && !"ALL".equals(status)) {
            Set<String> states = switch (status) {
                case "ACTIVE" -> ACTIVE;
                case "COMPLETED" -> COMPLETED;
                default -> {
                    require(ACTIVE.contains(status) || COMPLETED.contains(status) || "CANCELLED".equals(status),
                            400, "不支持的订单状态");
                    yield Set.of(status);
                }
            };
            sql.append(" AND o.status IN (:states)");
            args.addValue("states", states);
        }
        if (from != null) {
            sql.append(" AND o.created_at>=:start");
            args.addValue("start", Timestamp.from(Times.startOfDay(from)));
        }
        if (to != null) {
            sql.append(" AND o.created_at<:end");
            args.addValue("end", Timestamp.from(Times.endOfDayExclusive(to)));
        }
        if (orderId != null) {
            sql.append(" AND o.id=:order");
            args.addValue("order", orderId);
        }
        if (beforeId != null) {
            sql.append(" AND o.id<:cursor");
            args.addValue("cursor", beforeId);
        }
        // 独立的递增订单号用于滚动翻页。期间新建的订单不会导致已有条目重复。
        if (refundFilter != null) {
            // 先限定角色、日期与游标，再按聚合结果过滤，最后分页，避免漏掉后续符合条件的订单。
            sql.insert(0, "SELECT * FROM (").append(") history WHERE ").append(refundFilter);
        }
        sql.append(" ORDER BY ").append(refundFilter == null ? "o.id" : "history.id").append(" DESC LIMIT :fetch");
        args.addValue("fetch", limit + 1);
        List<Row> rows = db.query(sql.toString(), args, (rs, i) -> row(rs, user));
        if (rows.size() <= limit) return new Page(rows, null);
        return new Page(rows.subList(0, limit), rows.get(limit - 1).id());
    }

    public Detail detail(User user, long id) {
        List<Row> rows = list(user, "ALL", null, null, null, id, null, 1).items();
        require(!rows.isEmpty(), 404, "未找到最近 12 个月内可查看的订单");
        List<Event> events = db.query("""
                SELECT action, created_at FROM ride_events WHERE order_id=:id ORDER BY id
                """, Map.of("id", id), (rs, i) -> new Event(rs.getString("action"),
                Times.rfc3339(rs.getTimestamp("created_at").toInstant())));
        Row order = rows.getFirst();
        // 先确认本人订单或管理员权限，取消原因只在详情返回。旧订单可能没有取消快照。
        Cancellation cancellation = null;
        if ("CANCELLED".equals(order.status())) {
            cancellation = db.query("""
                    SELECT actor_role, prior_status, reason FROM ride_cancellation WHERE order_id=:id
                    """, Map.of("id", id), (rs, i) -> new Cancellation(rs.getString("actor_role"),
                    rs.getString("prior_status"), rs.getString("reason"))).stream().findFirst().orElse(null);
        }
        return new Detail(order, events, cancellation, OrderService.canCancel(user, order.status()));

    }

    private Row row(ResultSet rs, User user) throws SQLException {
        // 不使用可变昵称回填历史。除管理员外，只返回本人账号和另一方的编号。
        boolean admin = "ADMIN".equals(user.role());
        String passenger = admin || "PASSENGER".equals(user.role())
                ? rs.getString("passenger_name") : "#" + rs.getString("passenger_id");
        String driver = rs.getString("driver_id");
        if (driver != null) driver = admin || "DRIVER".equals(user.role())
                ? rs.getString("driver_name") : "#" + driver;
        if (rs.getString("rider_display")!=null) passenger=rs.getString("rider_display");
        if (rs.getString("driver_display")!=null) driver=rs.getString("driver_display");
        return new Row(rs.getString("id"), Times.rfc3339(rs.getTimestamp("created_at").toInstant()),
                rs.getLong("version"), rs.getString("status"), rs.getString("city"),
                rs.getString("origin_name"), rs.getString("destination_name"), passenger, driver,
                rs.getBigDecimal("distance_km"), rs.getBigDecimal("amount"), rs.getBigDecimal("quote_amount"),
                rs.getString("bill_id"), rs.getBigDecimal("bill_amount"), rs.getBigDecimal("actual_km"),
                rs.getBigDecimal("actual_minutes"), rs.getString("payment_status"),
                rs.getBigDecimal("paid_amount"), rs.getBigDecimal("refunded_amount"),rs.getString("plate_no"),
                rs.getString("vehicle_type"),rs.getString("vehicle_info"),rs.getString("service_type"),
                rs.getInt("pending_refunds")>0);
    }

    /** IF-16 分别取接单事件、资金流水和在线区间，按上海自然日计算。 */
    public Today today(User user) {
        AuthService.role(user, "DRIVER");
        Instant now = clock.instant();
        Instant start = Times.startOfDay(now.atZone(Times.ZONE).toLocalDate());
        var args = Map.of("id", user.id(), "start", Timestamp.from(start), "now", Timestamp.from(now));
        long accepted = db.queryForObject("""
                SELECT COUNT(DISTINCT order_id) FROM ride_events WHERE action='accept' AND actor_id=:id
                  AND created_at>=:start AND created_at<=:now
                """, args, Long.class);
        var totals = FundsIncome.today(db.getJdbcTemplate(), user.id(), now);
        return new Today(accepted, totals.income(), totals.refunds(), totals.net(),
                durations.onlineSecondsToday(Long.toString(user.id()), start, now));
    }
}
