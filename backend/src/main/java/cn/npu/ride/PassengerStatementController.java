package cn.npu.ride;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.ride.ApiError.require;

/** 乘客按行程核账，第三方渠道的实付也计入支出，独立于钱包余额变动。 */
@RestController
@RequestMapping("/api/finance")
public class PassengerStatementController {
    private final JdbcTemplate db;
    private final AuthService auth;

    public PassengerStatementController(JdbcTemplate db, AuthService auth) {
        this.db = db;
        this.auth = auth;
    }

    public record Entry(long orderId, String origin, String destination, Instant createdAt, BigDecimal amount,
        String channel, String status, boolean canPay, BigDecimal refunded, BigDecimal pendingRefund,
        String refundStatus, BigDecimal net) {
    }

    public record Statement(List<Entry> items, long total, int page, int size, BigDecimal paid, BigDecimal refunded,
        BigDecimal net, long openCount) {
    }

    // 按 checkout 的优先级每单只选一笔支付，再汇总其退款，避免失败重试导致账单重复。
    private static final String BILLS = """
        SELECT o.id AS order_id,o.origin_name,o.destination_name,b.created_at,b.amount,p.channel,
               COALESCE(p.status,'UNPAID') AS payment_status,
               CASE WHEN o.status='PAYMENT_REQUESTED' AND o.driver_id IS NOT NULL
                    AND o.amount=b.amount AND b.amount>0 AND (p.id IS NULL OR p.status='FAILED')
                    THEN 1 ELSE 0 END AS can_pay,
               CASE WHEN p.status='SUCCESS' THEN p.amount ELSE 0 END AS paid,
               SUM(CASE WHEN r.status='SUCCESS' THEN r.amount ELSE 0 END) AS refunded,
               SUM(CASE WHEN r.status='PENDING' THEN r.amount ELSE 0 END) AS pending_refund,
               COUNT(r.id) AS attempts
        FROM ride_orders o JOIN fare_bills b ON b.order_id=o.id
        LEFT JOIN money_payments p ON p.id=(
            SELECT m.id FROM money_payments m WHERE m.order_id=o.id AND m.passenger_id=o.passenger_id
            ORDER BY CASE m.status WHEN 'SUCCESS' THEN 0 WHEN 'UNKNOWN' THEN 1
                                   WHEN 'PENDING' THEN 2 ELSE 3 END,m.created_at DESC,m.id DESC LIMIT 1)
        LEFT JOIN money_refunds r ON r.order_id=o.id AND r.payment_id=p.id
        WHERE o.passenger_id=? AND (o.status='PAYMENT_REQUESTED' OR p.id IS NOT NULL)
        GROUP BY o.id,o.origin_name,o.destination_name,o.status,o.driver_id,o.amount,
                 b.created_at,b.amount,p.channel,p.id,p.status,p.amount
        """;
    private static final String OPEN = "(can_pay=1 OR payment_status IN ('PENDING','UNKNOWN'))";

    @GetMapping("/passenger-statement")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Statement statement(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "12") int size,
        @RequestParam(required = false) Long orderId, @RequestParam(defaultValue = "ALL") String status) {
        var user = auth.user(bearer);
        AuthService.role(user, "PASSENGER");
        require(page > 0 && page <= 1_000_000 && size > 0 && size <= 100, 400, "页码或每页条数无效");
        require(orderId == null || orderId > 0, 400, "订单编号无效");
        String filter = switch (status) {
            case "ALL" -> "1=1";
            case "OPEN" -> OPEN;
            case "REFUND" -> "attempts>0";
            default -> throw new ApiError.Failure(400, "账单状态无效");
        };
        if (orderId != null) {
            filter += " AND order_id=?";
        }

        // 汇总始终涵盖本人全部账单，筛选只改变列表与条数。两次查询使用同一快照。
        var params = new ArrayList<Object>();
        if (orderId != null) {
            params.add(orderId);
        }
        params.add(user.id());
        var totals = db.queryForMap("""
            SELECT COUNT(CASE WHEN %s THEN 1 END) AS matches_count,
                   COUNT(CASE WHEN %s THEN 1 END) AS open_count,
                   COALESCE(SUM(paid),0.00) AS paid,COALESCE(SUM(refunded),0.00) AS refunded
            FROM (%s) bills
            """.formatted(filter, OPEN, BILLS), params.toArray());
        params.clear();
        params.add(user.id());
        if (orderId != null) {
            params.add(orderId);
        }
        params.add(size);
        params.add((page - 1) * size);
        var rows = db.query("""
            SELECT * FROM (%s) bills WHERE %s
            ORDER BY CASE WHEN %s THEN 0 ELSE 1 END,created_at DESC,order_id DESC LIMIT ? OFFSET ?
            """.formatted(BILLS, filter, OPEN), (rs, index) -> {
            var amount = rs.getBigDecimal("amount");
            var refunded = rs.getBigDecimal("refunded");
            var pending = rs.getBigDecimal("pending_refund");
            String refundStatus = pending.signum() > 0 ? "PENDING" : refunded.compareTo(amount) >= 0 ? "FULL"
                : refunded.signum() > 0 ? "PARTIAL" : rs.getLong("attempts") > 0 ? "FAILED" : "NONE";
            return new Entry(rs.getLong("order_id"), rs.getString("origin_name"), rs.getString("destination_name"),
                rs.getTimestamp("created_at").toInstant(), amount, rs.getString("channel"),
                rs.getString("payment_status"), rs.getBoolean("can_pay"), refunded, pending, refundStatus,
                rs.getBigDecimal("paid").subtract(refunded));
        }, params.toArray());
        var paid = (BigDecimal)totals.get("paid");
        var refunded = (BigDecimal)totals.get("refunded");
        return new Statement(rows, ((Number)totals.get("matches_count")).longValue(), page, size, paid, refunded,
            paid.subtract(refunded), ((Number)totals.get("open_count")).longValue());
    }
}
