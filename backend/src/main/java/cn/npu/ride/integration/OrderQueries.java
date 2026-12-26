package cn.npu.ride.integration;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.api.PageResult;
import com.rh.common.time.Times;

import cn.npu.ride.AuthService.User;
import cn.npu.ride.OrderHistoryService;
import cn.npu.ride.OrderService;

import static cn.npu.ride.ApiError.require;

@Service
public class OrderQueries {
    private final JdbcTemplate db;
    private final LocalOrderPort port;
    private final OrderService orders;
    private final ObjectMapper mapper;

    public OrderQueries(JdbcTemplate db, LocalOrderPort port, OrderService orders, ObjectMapper mapper) {
        this.db = db;
        this.port = port;
        this.orders = orders;
        this.mapper = mapper;
    }

    private static final String SOURCE = """
        FROM ride_orders o JOIN ride_users p ON p.id=o.passenger_id
        LEFT JOIN ride_users d ON d.id=o.driver_id
        LEFT JOIN fare_cities c ON c.name=o.city
        """;
    private static final String SELECT = """
        SELECT o.*,c.code AS city_code,p.username AS passenger_name,d.username AS driver_name
        """;

    public record Filter(Integer page, Integer size, String statusGroup, LocalDate startDate, LocalDate endDate,
        Long orderNo, String passenger, String driver) {
    }

    public PageResult<Map<String, Object>> list(User user, Filter f) {
        boolean admin = "ADMIN".equals(user.role());
        int page = f.page() == null ? 1 : f.page(), size = f.size() == null ? 20 : f.size();
        require(page >= 1 && size >= 1 && size <= 100, 400, "页码从1开始，每页最多100条");
        OrderHistoryService.validateFilters(f.orderNo(), f.startDate(), f.endDate());
        String where = " WHERE 1=1";
        var args = new ArrayList<Object>();
        if (!admin) {
            where += user.role().equals("DRIVER") ? " AND o.driver_id=?" : " AND o.passenger_id=?";
            args.add(user.id());
        }
        LocalDate start = f.startDate();
        if (!admin) {
            where += " AND (o.created_at>=? OR o.status NOT IN ('PAID','CANCELLED'))";
            args.add(Timestamp.from(orders.historyStart()));
        }
        if (start != null) {
            where += " AND o.created_at>=?";
            args.add(Timestamp.from(start.atStartOfDay(Times.ZONE).toInstant()));
        }
        if (f.endDate() != null) {
            where += " AND o.created_at<?";
            args.add(Timestamp.from(f.endDate().plusDays(1).atStartOfDay(Times.ZONE).toInstant()));
        }
        if (f.orderNo() != null) {
            where += " AND o.id=?";
            args.add(f.orderNo());
        }
        if (admin && f.passenger() != null) {
            where += " AND p.username LIKE ?";
            args.add("%" + f.passenger() + "%");
        }
        if (admin && f.driver() != null) {
            where += " AND d.username LIKE ?";
            args.add("%" + f.driver() + "%");
        }
        where += switch (Objects.requireNonNullElse(f.statusGroup(), "ALL")) {
            case "ALL" -> "";
            case "PENDING" -> " AND o.status='WAITING'";
            case "ACCEPTED" -> " AND o.status IN ('ACCEPTED','PICKING_UP','ARRIVED')";
            case "IN_PROGRESS" -> user.role().equals("DRIVER")
                ? " AND o.status IN ('ACCEPTED','PICKING_UP','ARRIVED','IN_PROGRESS')" : " AND o.status='IN_PROGRESS'";
            case "UNPAID" -> " AND o.status IN ('FINISHED','PAYMENT_REQUESTED')";
            case "FINISHED", "COMPLETED" -> " AND o.status IN ('FINISHED','PAYMENT_REQUESTED','PAID')";
            case "PAID" -> " AND o.status='PAID'";
            case "ACTIVE" -> " AND o.status IN ('WAITING','ACCEPTED','PICKING_UP','ARRIVED','IN_PROGRESS')";
            case "CANCELLED" -> " AND o.status='CANCELLED'";
            default -> throw new cn.npu.ride.ApiError.Failure(400, "订单状态筛选无效");
        };
        long total = db.queryForObject("SELECT COUNT(*) " + SOURCE + where, Long.class, args.toArray());
        args.add(size);
        args.add((page - 1L) * size);
        var items = db.queryForList(SELECT + SOURCE + where + " ORDER BY o.id DESC LIMIT ? OFFSET ?", args.toArray())
            .stream().map(row -> summary(user, row)).toList();
        return PageResult.of(items, total, page, size);
    }

    private Map<String, Object> summary(User user, Map<String, Object> row) {
        var brief = port.toBrief(row);
        Map<String, Object> item = mapper.convertValue(brief, new TypeReference<>() {});
        item.put("orderNo", brief.orderId());
        item.put("createdAt", Times.rfc3339(((Timestamp)row.get("created_at")).toInstant()));
        item.put("distanceMeters", ((BigDecimal)row.get("distance_km")).movePointRight(3).intValue());
        item.put("amountFen", brief.estimatedAmountFen());
        item.put("canCancel", OrderService.canCancel(user, row.get("status").toString()));
        if ("ADMIN".equals(user.role())) {
            item.put("passengerName", row.get("passenger_name"));
            item.put("driverName", row.get("driver_name"));
        }
        return item;
    }

    public Map<String, Object> detail(User user, long id) {
        orders.detail(user, id);
        var row = db.queryForMap(SELECT + SOURCE + " WHERE o.id=?", id);
        var item = summary(user, row);
        var quotes = db.queryForList("""
            SELECT q.route_id,q.amount,q.duration_minutes FROM fare_order_quotes b
            JOIN fare_quotes q ON q.id=b.quote_id WHERE b.order_id=?
            """, id);
        if (!quotes.isEmpty()) {
            var q = quotes.get(0);
            item.put("routeId", q.get("route_id"));
            item.put("estimatedAmountFen", ((BigDecimal)q.get("amount")).movePointRight(2).longValue());
            item.put("durationMinutes", q.get("duration_minutes"));
        }
        if ("WAITING".equals(row.get("status"))) {
            // 超时任务在 C 的调度器处理前仍占用活动位，此时手动重派只会拿到过期任务。
            var active = db.queryForList("""
                SELECT CASE WHEN expires_at>? THEN 'PUSHED' ELSE 'REASSIGNING' END
                FROM t_dispatch_task WHERE order_id=? AND active_flag=1 AND status='PUSHED'
                """, String.class, Times.toDb(Times.nowInstant()), Long.toString(id));
            item.put("dispatchStatus", active.isEmpty() ? "FAILED" : active.get(0));
            db.queryForList("SELECT until_ms FROM t_dispatch_recovery WHERE order_id=?", Long.class, id).stream()
                .findFirst().ifPresent(until -> item.put("dispatchUntilMs", until));
        }
        item.put("events", orders.events(user, id));
        item.put("cancellation", db.queryForList("SELECT actor_role,reason FROM ride_cancellation WHERE order_id=?", id)
            .stream().findFirst().orElse(null));
        if (!"DRIVER".equals(user.role())) {
            item.put("payments", db.queryForList(
                "SELECT id,status,amount,channel,created_at FROM money_payments WHERE order_id=? ORDER BY created_at DESC",
                id));
            item.put("refunds",
                db.queryForList("SELECT id,status,amount,created_at FROM money_refunds WHERE order_id=?", id));
        }
        return item;
    }
}
