package cn.npu.ride;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.rh.common.time.Times;

/** 管理员按订单号核对持久化快照。分开查询各个一对多关系，避免多轮派单与多笔退款交叉重复。 */
@RestController
public class OrderTraceController {
    private final AuthService auth;
    private final OrderHistoryService history;
    private final JdbcTemplate db;

    public OrderTraceController(AuthService auth, OrderHistoryService history, JdbcTemplate db) {
        this.auth = auth;
        this.history = history;
        this.db = db;
    }

    public record Quote(String id, String routeId, String createdAt, String vehicleType, Integer ruleVersion,
        BigDecimal distanceKm, BigDecimal minutes, BigDecimal amount) {
    }

    public record Attempt(String id, int round, String driverId, String status, String reason, String createdAt,
        String pushedAt, String respondedAt, String expiresAt) {
    }

    public record Meter(String startedAt, String endedAt, Integer samples, Long meters, Long seconds,
        BigDecimal amount) {
    }

    public record Bill(String id, String createdAt, BigDecimal distanceKm, BigDecimal minutes, BigDecimal amount) {
    }

    public record Split(BigDecimal platform, BigDecimal driver, String createdAt) {
    }

    public record Payment(String id, String billId, String channel, BigDecimal amount, String status, String createdAt,
        BigDecimal platformRate, Split split) {
    }

    public record Refund(String id, String paymentId, BigDecimal amount, String status, String createdAt,
        String responsibility, String reason, Split reversal) {
    }

    public record Trace(String orderId, String createdAt, String status, Quote quote, List<Attempt> attempts,
        List<OrderHistoryService.Event> events, Meter meter, Bill bill, List<Payment> payments, List<Refund> refunds) {
    }

    @GetMapping("/api/admin/orders/{id}/trace")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Trace trace(@RequestHeader(value = "Authorization", required = false) String token, @PathVariable long id) {
        var user = auth.user(token);
        AuthService.role(user, "ADMIN");
        var detail = history.detail(user, id);
        var order = detail.order();
        var quote = db.query("""
            SELECT q.id,q.route_id,q.created_at,q.distance_km,q.duration_minutes,q.amount,r.vehicle_type,r.version
            FROM ride_orders o LEFT JOIN fare_order_quotes f ON f.order_id=o.id
            LEFT JOIN ride_booking b ON b.order_id=o.id LEFT JOIN fare_bills bill ON bill.order_id=o.id
            JOIN fare_quotes q ON q.id=COALESCE(f.quote_id,b.quote_id,bill.quote_id)
            LEFT JOIN fare_rules r ON r.id=q.rule_id WHERE o.id=?
            """,
            (rs, n) -> new Quote(rs.getString("id"), rs.getString("route_id"), time(rs, "created_at"),
                rs.getString("vehicle_type"), rs.getObject("version", Integer.class), rs.getBigDecimal("distance_km"),
                rs.getBigDecimal("duration_minutes"), rs.getBigDecimal("amount")),
            id).stream().findFirst().orElse(null);
        // 重新匹配可能重置轮次，按实际创建时刻和任务主键稳定排序。
        var attempts = db.query("""
            SELECT attempt_id,round,driver_id,status,reject_reason,created_at,pushed_at,responded_at,expires_at
            FROM t_dispatch_task WHERE order_id=? ORDER BY created_at,id
            """,
            (rs, n) -> new Attempt(rs.getString("attempt_id"), rs.getInt("round"), rs.getString("driver_id"),
                rs.getString("status"), rs.getString("reject_reason"), utc(rs, "created_at"), utc(rs, "pushed_at"),
                utc(rs, "responded_at"), utc(rs, "expires_at")),
            order.id());
        var meter = db
            .query(
                """
                    SELECT started_ms,ended_ms,sample_count,distance_m,duration_seconds,amount FROM ride_trip_meter WHERE order_id=?
                    """,
                (rs, n) -> new Meter(epoch(rs, "started_ms"), epoch(rs, "ended_ms"),
                    rs.getObject("sample_count", Integer.class), rs.getObject("distance_m", Long.class),
                    rs.getObject("duration_seconds", Long.class), rs.getBigDecimal("amount")),
                id)
            .stream().findFirst().orElse(null);
        var bill = db
            .query("SELECT created_at FROM fare_bills WHERE order_id=?", (rs, n) -> new Bill(order.billId(),
                time(rs, "created_at"), order.actualKm(), order.actualMinutes(), order.billAmount()), id)
            .stream().findFirst().orElse(null);
        var payments = db.query("""
            SELECT p.id,p.bill_id,p.channel,p.amount,p.status,p.created_at,s.platform_rate,
                   s.platform_amount,s.driver_amount,s.created_at split_at
            FROM money_payments p LEFT JOIN money_payment_splits s ON s.payment_id=p.id
            WHERE p.order_id=? ORDER BY p.created_at,p.id
            """,
            (rs, n) -> new Payment(rs.getString("id"), rs.getString("bill_id"), rs.getString("channel"),
                rs.getBigDecimal("amount"), rs.getString("status"), time(rs, "created_at"),
                rs.getBigDecimal("platform_rate"), split(rs)),
            id);
        var refunds = db.query("""
            SELECT r.id,r.payment_id,r.amount,r.status,r.created_at,r.reason,v.responsibility,
                   s.platform_amount,s.driver_amount,s.created_at split_at
            FROM money_refunds r LEFT JOIN money_refund_reviews v ON v.refund_id=r.id
            LEFT JOIN money_refund_splits s ON s.refund_id=r.id
            WHERE r.order_id=? ORDER BY r.created_at,r.id
            """,
            (rs, n) -> new Refund(rs.getString("id"), rs.getString("payment_id"), rs.getBigDecimal("amount"),
                rs.getString("status"), time(rs, "created_at"), rs.getString("responsibility"), rs.getString("reason"),
                split(rs)),
            id);
        return new Trace(order.id(), order.createdAt(), order.status(), quote, attempts, detail.events(), meter, bill,
            payments, refunds);
    }

    private static Split split(ResultSet rs) throws SQLException {
        if (rs.getObject("split_at") == null) {
            return null;
        }
        return new Split(rs.getBigDecimal("platform_amount"), rs.getBigDecimal("driver_amount"), time(rs, "split_at"));
    }

    private static String time(ResultSet rs, String name) throws SQLException {
        var value = rs.getTimestamp(name);
        return value == null ? null : value.toInstant().toString();
    }

    // 调度 DATETIME 保存 UTC 本地时间，资金 TIMESTAMP 由 JDBC 做时区转换。
    private static String utc(ResultSet rs, String name) throws SQLException {
        var instant = Times.fromDb(rs.getObject(name, LocalDateTime.class));
        return instant == null ? null : instant.toString();
    }

    private static String epoch(ResultSet rs, String name) throws SQLException {
        var ms = rs.getObject(name, Long.class);
        return ms == null ? null : Instant.ofEpochMilli(ms).toString();
    }
}
