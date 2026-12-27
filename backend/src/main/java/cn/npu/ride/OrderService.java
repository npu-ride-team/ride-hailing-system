package cn.npu.ride;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rh.common.time.Times;
import com.rh.dispatch.domain.service.WorkStatusService;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;

import cn.npu.ride.AuthService.User;
import cn.npu.ride.integration.BookingRoutes;
import cn.npu.ride.integration.QuotedDispatchBridge;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

@Service
public class OrderService {
    private final Clock clock;
    private final JdbcTemplate db;
    private final TripMeter meter;
    private final OrderJournal journal;
    private final QuotedDispatchBridge dispatch;
    private final BookingRoutes bookingRoutes;
    private final WorkStatusRepository workStates;
    private final DriverEligibilityService eligibility;
    private final ServiceAreas areas;
    private final SplitService splits;
    private final PaymentUpdates payments;
    private final ObjectProvider<WorkStatusService> work;
    private static final String ORDER_WITH_FARE = """
        SELECT o.*, f.quote_id, s.display_name AS driver_display, s.plate_no, s.vehicle_info,
               b.id AS bill_id, b.distance_km AS actual_km,
               b.duration_minutes AS actual_minutes, q.amount AS quoted_amount, r.vehicle_type,
               (SELECT MAX(e.created_at) FROM ride_events e
                WHERE e.order_id=o.id AND e.action='remind-payment') AS reminded_at,
               (SELECT p.status FROM money_payments p WHERE p.order_id=o.id
                ORDER BY CASE p.status WHEN 'SUCCESS' THEN 0 WHEN 'UNKNOWN' THEN 1
                WHEN 'PENDING' THEN 2 ELSE 3 END, p.created_at DESC LIMIT 1) AS payment_status
        FROM ride_orders o
        LEFT JOIN ride_parties s ON s.order_id=o.id AND s.party='DRIVER'
        LEFT JOIN fare_order_quotes f ON f.order_id=o.id
        LEFT JOIN fare_quotes q ON f.quote_id=q.id
        LEFT JOIN fare_rules r ON r.id=q.rule_id
        LEFT JOIN fare_bills b ON b.order_id=o.id
        """;

    public OrderService(JdbcTemplate db, QuotedDispatchBridge dispatch, WorkStatusRepository workStates,
        ObjectProvider<WorkStatusService> work, DriverEligibilityService eligibility, PaymentUpdates payments,
        BookingRoutes bookingRoutes, TripMeter meter, OrderJournal journal, Clock clock, ServiceAreas areas,
        SplitService splits) {
        this.clock = clock;
        this.splits = splits;
        this.areas = areas;
        this.meter = meter;
        this.journal = journal;
        this.bookingRoutes = bookingRoutes;
        this.payments = payments;
        this.eligibility = eligibility;
        this.db = db;
        this.dispatch = dispatch;
        this.workStates = workStates;
        this.work = work;
    }

    @Transactional
    public Map<String, Object> createQuoted(User user, String quoteId, String origin, String destination, String key) {
        role(user, "PASSENGER");
        require(key != null && !key.isBlank() && key.length() <= 80, 400, "请提供有效的 Idempotency-Key");
        lockUser(user.id());
        // 管理员可能在请求通过鉴权后先获得用户行锁。等待结束后只接受当前可用的账号。
        require(
            db.queryForList("SELECT user_id FROM ride_identity WHERE user_id=? AND enabled=FALSE FOR UPDATE", user.id())
                .isEmpty(),
            403, "账号已停用，请联系管理员");
        var qs = db.queryForList(
            "SELECT q.*,r.city_code AS code,r.vehicle_type FROM fare_quotes q JOIN fare_rules r ON q.rule_id=r.id WHERE q.id=?",
            quoteId);
        require(!qs.isEmpty(), 404, "报价不存在");
        var q = qs.get(0);
        require(((Number)q.get("owner_id")).longValue() == user.id(), 403, "报价不属于当前乘客");
        // 在管理端共用的行锁内读取城市名和开关，避免并发改名时写入旧城市名。
        var city = db.queryForMap("SELECT enabled,name FROM fare_cities WHERE code=? FOR UPDATE", q.get("code"));
        db.queryForMap("SELECT id FROM fare_quotes WHERE id=? FOR UPDATE", quoteId);
        var prior = db.queryForList("SELECT order_id FROM fare_order_quotes WHERE quote_id=? FOR UPDATE", quoteId);
        if (!prior.isEmpty()) {
            var old = raw(((Number)prior.get(0).get("order_id")).longValue());
            require(old.get("origin_name").equals(origin) && old.get("destination_name").equals(destination), 409,
                "重复建单参数不一致");
            return old;
        }
        require(((java.sql.Timestamp)q.get("expires_at")).toInstant().isAfter(clock.instant()), 409, "报价已过期，请重新报价");
        require(Boolean.TRUE.equals(city.get("enabled")), 409, "城市已停用");
        areas.requireActiveType((String)q.get("code"), (String)q.get("vehicle_type"));
        var verified = bookingRoutes.load(q.get("route_id").toString(), q.get("code").toString());
        require(verified.km().compareTo((BigDecimal)q.get("distance_km")) == 0
            && verified.minutes().compareTo((BigDecimal)q.get("duration_minutes")) == 0, 409, "报价里程或时长与路线不一致");
        var actual = verified.route();
        var routes = db.queryForList("SELECT * FROM fare_quote_routes WHERE quote_id=?", quoteId);
        if (!routes.isEmpty()) {
            var route = routes.get(0);
            require(origin.equals(route.get("origin_name")) && destination.equals(route.get("destination_name")), 409,
                "起终点与报价不一致，请重新预估");
            require(sameCoordinate(route.get("origin_lng"), actual.originLng())
                && sameCoordinate(route.get("origin_lat"), actual.originLat())
                && sameCoordinate(route.get("dest_lng"), actual.destLng())
                && sameCoordinate(route.get("dest_lat"), actual.destLat()), 409, "报价坐标与规划路线不一致，请重新预估");
        }
        long id = insert(user, city.get("name").toString(), origin, destination, (BigDecimal)q.get("distance_km"),
            (BigDecimal)q.get("amount"));
        db.update("UPDATE ride_orders SET origin_lng=?,origin_lat=?,dest_lng=?,dest_lat=?,version=1 WHERE id=?",
            actual.originLng(), actual.originLat(), actual.destLng(), actual.destLat(), id);
        db.update("""
            INSERT INTO ride_booking(order_id,passenger_id,request_key,quote_id,distance_meters,duration_seconds)
            VALUES (?,?,?,?,?,?)
            """, id, user.id(), key, quoteId, actual.distanceMeters(), actual.durationSeconds());
        db.update("INSERT INTO fare_order_quotes(order_id,quote_id) VALUES (?,?)", id, quoteId);
        splits.snapshot(id, (String)q.get("code"), (String)q.get("vehicle_type"));
        dispatch.schedule(id);
        return raw(id);
    }

    @Transactional
    public void applyBill(long id) {
        var rows = db.queryForList("SELECT amount FROM fare_bills WHERE order_id=?", id);
        require(!rows.isEmpty(), 409, "请先生成最终账单");
        require(db.update("UPDATE ride_orders SET amount=? WHERE id=? AND status IN ('FINISHED','PAYMENT_REQUESTED')",
            rows.get(0).get("amount"), id) == 1, 409, "订单状态不允许结算");
    }

    private static boolean sameCoordinate(Object quoted, double planned) {
        return quoted instanceof BigDecimal value && value.compareTo(BigDecimal.valueOf(planned)) == 0;
    }

    private Map<String, Object> raw(long id) {
        var rows = db.queryForList(ORDER_WITH_FARE + " WHERE o.id=?", id);
        require(!rows.isEmpty(), 404, "订单不存在");
        return rows.get(0);
    }

    private void lockUser(long id) {
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, id);
    }

    /** 行程占用判定：只有"进行中"(1-5)的单才占用运力；到达终点(6)/发起收款(7)挂后台，不阻塞新单。 */
    private int activeTrip(String column, long userId) {
        return db.queryForObject(
            "SELECT COUNT(*) FROM ride_orders WHERE " + column
                + "=? AND status IN ('WAITING','ACCEPTED','PICKING_UP','ARRIVED','IN_PROGRESS')",
            Integer.class, userId);
    }

    private long insert(User user, String city, String origin, String destination, BigDecimal distance,
        BigDecimal amount) {
        role(user, "PASSENGER");
        lockUser(user.id());
        require(activeTrip("passenger_id", user.id()) == 0, 409, "请先完成进行中的行程");
        require(!origin.trim().equals(destination.trim()), 400, "起点和终点不能相同");
        var key = new GeneratedKeyHolder();
        db.update(c -> {
            var p = c.prepareStatement(
                "INSERT INTO ride_orders(passenger_id,city,origin_name,destination_name,distance_km,amount,status) VALUES (?,?,?,?,?,?,'WAITING')",
                new String[] {"id"});
            p.setLong(1, user.id());
            p.setString(2, city);
            p.setString(3, origin);
            p.setString(4, destination);
            p.setBigDecimal(5, distance);
            p.setBigDecimal(6, amount);
            return p;
        }, key);
        long id = Objects.requireNonNull(key.getKey()).longValue();
        journal.record(id, user.id(), "CREATE", null, null);
        return id;
    }

    public Instant historyStart() {
        return OrderHistoryService.cutoff(clock.instant());
    }

    public List<Map<String, Object>> list(User user) {
        return list(user, null, 100, false);
    }

    public List<Map<String, Object>> list(User user, Long before, int limit, boolean open) {
        require(limit >= 1 && limit <= 100 && (before == null || before > 0), 400, "每页最多100条");
        boolean admin = "ADMIN".equals(user.role());
        var sql = new StringBuilder(ORDER_WITH_FARE).append(" WHERE o.id<?");
        var args = new ArrayList<Object>();
        args.add(before == null ? Long.MAX_VALUE : before);
        if (!admin) {
            sql.append("DRIVER".equals(user.role()) ? " AND o.driver_id=?" : " AND o.passenger_id=?");
            args.add(user.id());
            if (!open) {
                sql.append(" AND (o.created_at>=? OR o.status NOT IN ('PAID','CANCELLED'))");
                args.add(java.sql.Timestamp.from(historyStart()));
            }
        }
        if (open) {
            sql.append(" AND o.status NOT IN ('PAID','CANCELLED')");
        }
        args.add(limit);
        return db.queryForList(sql.append(" ORDER BY o.id DESC LIMIT ?").toString(), args.toArray());
    }

    public List<Map<String, Object>> available(User user) {
        role(user, "DRIVER");
        require(user.approved() && user.online(), 403, "请先通过审核并开启接单");
        eligibility.requireEligible(user.id());
        if (activeTrip("driver_id", user.id()) > 0) {
            return List.of();
        }
        var cities = operatingCities(user.id());
        if (cities.isEmpty()) {
            return List.of();
        }
        var args = new ArrayList<Object>(cities);
        var types = eligibility.serviceTypes(user.id());
        if (types.isEmpty()) {
            return List.of();
        }
        args.addAll(types);
        args.add(Long.toString(user.id()));
        args.add(Times.toDb(clock.instant()));
        return db.queryForList("""
            SELECT o.id, o.city, o.origin_name, o.destination_name, o.distance_km,
                   o.amount, o.status, o.created_at, o.origin_lng, o.origin_lat, r.vehicle_type
            FROM ride_orders o JOIN fare_cities c ON o.city=c.name
            LEFT JOIN fare_order_quotes f ON f.order_id=o.id
            LEFT JOIN fare_quotes q ON f.quote_id=q.id
            LEFT JOIN fare_rules r ON r.id=q.rule_id
            WHERE o.status='WAITING' AND c.enabled=TRUE AND c.code IN (%s)
            AND (f.quote_id IS NULL OR (r.vehicle_type IN (%s) AND NOT EXISTS (
                SELECT 1 FROM fare_paused_services p WHERE p.city_code=c.code AND p.vehicle_type=r.vehicle_type)))
            AND (o.origin_lng IS NULL OR EXISTS (
                SELECT 1 FROM t_dispatch_task t WHERE t.order_id=CONCAT('',o.id)
                AND t.driver_id=? AND t.active_flag=1 AND t.status='PUSHED' AND t.expires_at>?
            )) ORDER BY o.id LIMIT 100
            """.formatted(String.join(",", Collections.nCopies(cities.size(), "?")),
            String.join(",", Collections.nCopies(types.size(), "?"))), args.toArray());
    }

    private List<String> operatingCities(long driver) {
        return workStates.find(Long.toString(driver)).map(s -> s.operatingCityCodes()).orElse(List.of());
    }

    private void checkCandidate(long driver, long id, Map<String, Object> order) {
        if (order.get("vehicle_type") instanceof String vehicle) {
            eligibility.requireEligible(driver, vehicle);
        } else {
            eligibility.requireEligible(driver);
        }
        if (order.get("origin_lng") != null) {
            var candidates = db.queryForList("""
                SELECT driver_id FROM t_dispatch_task WHERE order_id=? AND active_flag=1
                AND status='PUSHED' AND expires_at>? FOR UPDATE
                """, String.class, Long.toString(id), Times.toDb(clock.instant()));
            require(candidates.contains(Long.toString(driver)), 409, "该派单不属于当前司机或已过期");
        }
        if (order.get("quote_id") != null || order.get("origin_lng") != null) {
            var enabled = db.queryForList("SELECT code FROM fare_cities WHERE name=? AND enabled=TRUE", String.class,
                order.get("city"));
            if (!enabled.isEmpty() && order.get("vehicle_type") instanceof String type) {
                eligibility.requireEligible(driver, type, enabled.getFirst());
            }
            require(!enabled.isEmpty() && operatingCities(driver).contains(enabled.get(0)), 403, "该订单不在司机的运营城市内");
        }
    }

    public Map<String, Object> detail(User user, long id) {
        var o = raw(id);
        boolean own = ((Number)o.get("passenger_id")).longValue() == user.id()
            || (o.get("driver_id") != null && ((Number)o.get("driver_id")).longValue() == user.id());
        boolean admin = "ADMIN".equals(user.role());
        require(admin || own, 403, "无权查看此订单");
        if (!admin && Set.of("PAID", "CANCELLED").contains(o.get("status"))) {
            var created = ((java.sql.Timestamp)o.get("created_at")).toInstant();
            require(!created.isBefore(historyStart()), 404, "订单已超出近12个月的查询范围");
        }
        return o;
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String, Object> action(User user, long id, String action) {
        return action(user, id, action, null);
    }

    /** 无版本的旧客户端只能撤回待接单，不能取消刚被司机接走的行程。 */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String, Object> cancelWaiting(User user, long id, String reason) {
        var order = detail(user, id);
        require("PASSENGER".equals(user.role()) && Set.of("WAITING", "CANCELLED").contains(order.get("status")), 409,
            "请刷新后确认订单版本");
        return cancel(user, id, versionOf(order), reason);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String, Object> action(User user, long id, String action, Long expectedVersion) {
        if ("cancel".equals(action)) {
            return expectedVersion == null ? cancelWaiting(user, id, "") : cancel(user, id, expectedVersion, "");
        }
        if ("remind-payment".equals(action)) {
            payments.remind(user, id);
            return raw(id);
        }
        String prior = "WAITING";
        if (action.equals("accept")) {
            role(user, "DRIVER");
            lockUser(user.id());
            var fresh = db.queryForMap("SELECT online,approved FROM ride_users WHERE id=?", user.id());
            require(Boolean.TRUE.equals(fresh.get("online")) && Boolean.TRUE.equals(fresh.get("approved")), 403,
                "请先通过审核并开启接单");
            checkVersion(locked(id), expectedVersion);
            var existing = raw(id);
            if (existing.get("driver_id") != null && ((Number)existing.get("driver_id")).longValue() == user.id()
                && existing.get("status").equals("ACCEPTED")) {
                return existing;
            }
            require(activeTrip("driver_id", user.id()) == 0, 409, "请先完成当前进行中的行程");
            require(!"CANCELLED".equals(existing.get("status")), 409, "订单已取消，请刷新待接任务");
            require("WAITING".equals(existing.get("status")), 409, "订单已被接走或状态已变化");
            checkCandidate(user.id(), id, existing);
            require(db.update(
                "UPDATE ride_orders SET driver_id=?,status='ACCEPTED',version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='WAITING'",
                user.id(), id) == 1, 409, "订单已被接走或状态已变化");
        } else {
            // 兼容端口的预读与实际执行之间可能发生另一个动作。拿到行锁后再核对客户端版本。
            checkVersion(locked(id), expectedVersion);
            var o = detail(user, id);
            String from, to;
            prior = o.get("status").toString();
            var step = DriverStep.forEvent(action).orElse(null);
            if (step != null) {
                role(user, "DRIVER");
                require(o.get("driver_id") != null && ((Number)o.get("driver_id")).longValue() == user.id(), 403,
                    "只能操作本人接单");
                if (step == DriverStep.REQUEST_PAY && o.get("quote_id") != null) {
                    require(o.get("bill_id") != null, 409, "请先完成实际账单结算");
                }
                from = step.from;
                to = step.to;
            } else if (action.equals("pay")) {
                require(db.queryForObject("SELECT COUNT(*) FROM fare_order_quotes WHERE order_id=?", Integer.class,
                    id) == 0, 409, "计价订单请通过资金接口支付");
                role(user, "PASSENGER");
                require(((Number)o.get("passenger_id")).longValue() == user.id(), 403, "只能支付本人订单");
                if (o.get("status").equals("PAID")) {
                    return o;
                }
                from = "PAYMENT_REQUESTED";
                to = "PAID";
            } else {
                throw new ApiError.Failure(400, "未知订单操作");
            }
            if (action.equals("start") || action.equals("finish")
                || (action.equals("arrive") && o.get("quote_id") != null)) {
                // 先锁订单再锁司机，延迟到达的重复请求应报告状态冲突，不误报定位失效。
                require(from.equals(prior), 409, "订单状态不允许此操作，请刷新");
                if ("start".equals(action)) {
                    require(db.queryForList(
                        "SELECT order_id FROM ride_board_code WHERE order_id=? AND (verified_by IS NULL OR verified_by<>?)",
                        id, user.id()).isEmpty(), 409, "请先核对乘车码");
                }
                dispatch.validateLocation(o, action);
            }
            // 只有不绑定报价的旧订单允许省略接驾动作。
            if (action.equals("arrive") && o.get("quote_id") == null) {
                require(db.update(
                    "UPDATE ride_orders SET status=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status IN ('ACCEPTED','PICKING_UP')",
                    to, id) == 1, 409, "订单状态不允许此操作，请刷新");
            } else {
                require(db.update(
                    "UPDATE ride_orders SET status=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status=?",
                    to, id, from) == 1, 409, "订单状态不允许此操作，请刷新");
            }
        }
        if ("start".equals(action)) {
            meter.start(id);
        }
        if ("finish".equals(action)) {
            meter.finish(id, user);
        }
        journal.record(id, user.id(), action, prior, null);
        if ("request-payment".equals(action)) {
            payments.requested(id);
        }
        var updated = raw(id);
        dispatch.callback(updated, action);
        // 到达目的地并完成实际账单后自动发起收款，司机和乘客无需再确认收款；有异议可查看行程并反馈。
        if ("finish".equals(action) && "FINISHED".equals(updated.get("status"))
            && requestPaymentAutomatically(user, id)) {
            return raw(id);
        }
        return updated;
    }

    private boolean requestPaymentAutomatically(User driver, long id) {
        if (db.queryForObject("SELECT COUNT(*) FROM fare_order_quotes WHERE order_id=?", Integer.class, id) == 0
            || db.queryForObject("SELECT COUNT(*) FROM fare_bills WHERE order_id=?", Integer.class, id) == 0) {
            return false;
        }
        require(db.update(
            "UPDATE ride_orders SET status='PAYMENT_REQUESTED',version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='FINISHED'",
            id) == 1, 409, "订单状态不允许自动发起收款");
        journal.record(id, driver.id(), "request-payment", "FINISHED", "到达目的地自动发起收款");
        payments.requested(id);
        return true;
    }

    private static long versionOf(Map<String, Object> order) {
        return ((Number)order.get("version")).longValue();
    }

    private static void checkVersion(Map<String, Object> lockedOrder, Long expected) {
        require(expected == null || versionOf(lockedOrder) == expected, 409, "订单已更新，请刷新后再确认");
    }

    public static boolean canCancel(User actor, String status) {
        return switch (status) {
            case "WAITING" -> actor.role().equals("PASSENGER") || actor.role().equals("ADMIN");
            case "ACCEPTED", "PICKING_UP", "ARRIVED" -> true;
            default -> false;
        };
    }

    @Transactional
    public Map<String, Object> cancel(User actor, long id, long version, String reason) {
        var current = locked(id);
        detail(actor, id);
        String previous = current.get("status").toString();
        if (previous.equals("CANCELLED")) {
            return current;
        }
        require(canCancel(actor, previous), 409, "当前状态不能取消订单");
        String note = reason == null ? "" : reason.strip();
        require(note.length() <= 200, 400, "取消原因不能超过200字");
        require(!note.isBlank() || actor.role().equals("PASSENGER")
            || (actor.role().equals("DRIVER") && previous.equals("ACCEPTED")), 400, "请填写取消原因");
        require(db.update("""
            UPDATE ride_orders SET status='CANCELLED',version=version+1,updated_at=CURRENT_TIMESTAMP
            WHERE id=? AND status=? AND version=?
            """, id, previous, version) == 1, 409, "订单已更新，请刷新后再确认");
        db.update("INSERT INTO ride_cancellation(order_id,actor_role,prior_status,reason,trace_id) VALUES (?,?,?,?,?)",
            id, actor.role(), previous, note, com.rh.common.trace.TraceContext.traceId());
        journal.record(id, actor.id(), "cancel", previous, note);
        var updated = raw(id);
        dispatch.callback(updated, "cancel");
        return updated;
    }

    public Map<String, Object> locked(long id) {
        var rows = db.queryForList("SELECT * FROM ride_orders WHERE id=? FOR UPDATE", id);
        require(!rows.isEmpty(), 404, "订单不存在");
        return rows.get(0);
    }

    /** 在途不能走普通取消。管理员核实后按已发生的行程计费，释放运力并保留原因。 */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void interrupt(User actor, long id, long version, String reason) {
        role(actor, "ADMIN");
        require(reason != null && !reason.isBlank() && reason.length() <= 200, 400, "请填写核实后的中止原因，最多200字");
        var o = locked(id);
        require("IN_PROGRESS".equals(o.get("status")), 409, "仅可提前结束正在行驶的订单");
        require(db.update("""
            UPDATE ride_orders SET status='FINISHED',version=version+1,updated_at=CURRENT_TIMESTAMP
            WHERE id=? AND status='IN_PROGRESS' AND version=?
            """, id, version) == 1, 409, "订单已更新，请刷新");
        meter.finish(id, actor);
        journal.record(id, actor.id(), "interrupt", "IN_PROGRESS", reason.strip());
        var finished = raw(id);
        dispatch.callback(finished, "finish");
        // 发生失联时不能再依赖司机发起收款。仅已生成实际账单的计价订单进入待付。
        if (finished.get("quote_id") != null) {
            require(db.update("""
                UPDATE ride_orders SET status='PAYMENT_REQUESTED', version=version+1, updated_at=CURRENT_TIMESTAMP
                WHERE id=? AND status='FINISHED' AND EXISTS (SELECT 1 FROM fare_bills WHERE order_id=?)
                """, id, id) == 1, 409, "请先核对中止行程的实际账单");
            journal.record(id, actor.id(), "request-payment", "FINISHED", "行程中止，按实际里程和时长结算");
            payments.requested(id);
        }
    }

    @Transactional
    public void confirmPayment(long order) {
        var paid = db.queryForList("SELECT id FROM money_payments WHERE order_id=? AND status='SUCCESS'", order);
        require(!paid.isEmpty(), 409, "缺少成功支付事实");
        var o = raw(order);
        if (o.get("status").equals("PAID")) {
            return;
        }
        require(db.update(
            "UPDATE ride_orders SET status='PAID',version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='PAYMENT_REQUESTED'",
            order) == 1, 409, "订单不允许支付确认");
        // 订单状态落后而账务已入账时，仅补齐状态，不把恢复动作记成乘客再次支付。
        if (db.queryForObject("SELECT COUNT(*) FROM ride_events WHERE order_id=? AND action='PAYMENT_CONFIRMED'",
            Integer.class, order) == 0) {
            journal.record(order, ((Number)o.get("passenger_id")).longValue(), "PAYMENT_CONFIRMED", "PAYMENT_REQUESTED",
                null);
        } else {
            journal.recoveredPayment(order);
        }
        payments.result(order, "PAID");
    }

    @Transactional
    public void recordRefund(long order, String refund) {
        require(db.queryForObject("SELECT COUNT(*) FROM money_refunds WHERE id=? AND order_id=? AND status='SUCCESS'",
            Integer.class, refund, order) == 1, 409, "缺少退款事实");
        var paid = locked(order);
        require("PAID".equals(paid.get("status")), 409, "只能同步已支付订单的退款");
        if (!db.queryForList("SELECT refund_id FROM ride_refund_receipt WHERE refund_id=? FOR UPDATE", refund)
            .isEmpty()) {
            return;
        }
        db.update("INSERT INTO ride_refund_receipt(refund_id,order_id) VALUES (?,?)", refund, order);
        var actor = db.queryForObject("SELECT actor_id FROM money_refunds WHERE id=?", Long.class, refund);
        journal.record(order, actor, "REFUND_CONFIRMED", "PAID", "退款已确认");
    }

    public List<Map<String, Object>> events(User user, long id) {
        detail(user, id);
        return db.queryForList("SELECT action,actor_id,created_at FROM ride_events WHERE order_id=? ORDER BY id", id);
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void online(User user, boolean online) {
        role(user, "DRIVER");
        lockUser(user.id());
        require(user.approved(), 403, "司机尚未审核通过");
        require(online || activeTrip("driver_id", user.id()) == 0, 409, "行程进行中，不能收车");
        String driverId = Long.toString(user.id());
        if (online) {
            eligibility.requireEligible(user.id());
            require(!operatingCities(user.id()).isEmpty(), 409, "请先设置运营城市");
            work.getObject().goOnline(driverId, null);
        } else {
            work.getObject().goOffline(driverId, null);
        }
    }
}
