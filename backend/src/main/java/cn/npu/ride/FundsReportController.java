package cn.npu.ride;

import com.rh.common.time.Times;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static cn.npu.ride.ApiError.require;

/** 以单体的行程、计费快照和实际钱包流水生成 D 端报表。金额按前端组件约定传整数分。 */
@RestController
@RequestMapping("/api/finance")
@Transactional(readOnly = true)
public class FundsReportController {
    private final AuthService auth;
    private final OrderHistoryService history;
    private final NamedParameterJdbcTemplate db;
    private final Clock clock;

    public FundsReportController(AuthService auth, OrderHistoryService history,
                                 NamedParameterJdbcTemplate db, Clock clock) {
        this.auth = auth;
        this.history = history;
        this.db = db;
        this.clock = clock;
    }

    public record Day(LocalDate date, long paymentCount, long refundCount, long incomeFen, long refundedFen) {}

    @GetMapping("/reports/daily")
    public List<Day> daily(@RequestHeader(value = "Authorization", required = false) String token,
                           @RequestParam(defaultValue = "7") int days,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end) {
        var user = auth.user(token);
        boolean driver = "DRIVER".equals(user.role());
        require(driver || "ADMIN".equals(user.role()), 403, "只有司机或管理员可查看收入报表");
        require(days > 0 && days <= 31, 400, "每次可查询 1–31 天");
        LocalDate today = Times.today(clock);
        if (end == null) end = today;
        require(!end.isAfter(today) && end.getYear() >= 1001, 400, "请选择有效的截止日期");
        LocalDate start = end.minusDays(days - 1L);
        var totals = new LinkedHashMap<LocalDate, Day>();
        for (int i = 0; i < days; i++) {
            var date = start.plusDays(i);
            totals.put(date, new Day(date, 0, 0, 0, 0));
        }

        // 北京时间日界由应用算好，避免数据库时区差异。在库内聚合，最多传回 31 行。
        var params = new org.springframework.jdbc.core.namedparam.MapSqlParameterSource()
                .addValue("start",Timestamp.from(Times.startOfDay(start)))
                .addValue("stop",Timestamp.from(Times.endOfDayExclusive(end)))
                .addValue("driver",user.id());
        StringBuilder dayNo=new StringBuilder("CASE ");
        for (int i=1;i<=days;i++) {
            dayNo.append(" WHEN created_at < :d").append(i).append(" THEN ").append(i-1);
            params.addValue("d"+i,Timestamp.from(Times.startOfDay(start.plusDays(i))));
        }
        dayNo.append(" END");
        String sql = """
                SELECT %s AS day_no,
                       SUM(CASE WHEN kind='INCOME' THEN 1 ELSE 0 END) AS payments,
                       SUM(CASE WHEN kind='REFUND_DEBIT' THEN 1 ELSE 0 END) AS refunds,
                       SUM(CASE WHEN kind='INCOME' THEN delta ELSE 0 END) AS income,
                       SUM(CASE WHEN kind='REFUND_DEBIT' THEN -delta ELSE 0 END) AS refunded
                FROM money_ledger
                WHERE kind IN ('INCOME','REFUND_DEBIT') AND created_at>=:start AND created_at<:stop
                """.formatted(dayNo) + (driver ? " AND owner_id=:driver" : "") + " GROUP BY day_no";
        db.query(sql, params, rs -> {
            var date = start.plusDays(rs.getInt("day_no"));
            totals.put(date,new Day(date,rs.getLong("payments"),rs.getLong("refunds"),
                    fen(rs.getBigDecimal("income")),fen(rs.getBigDecimal("refunded"))));
        });
        return List.copyOf(totals.values());
    }

    public record Receipt(String id, String orderId, String billId, String channel, long amountFen,
                          String status, String paidAt) {}

    @GetMapping("/orders/{orderId}/payments/{paymentId}/receipt")
    public Receipt receipt(@RequestHeader(value = "Authorization", required = false) String token,
                           @PathVariable long orderId, @PathVariable String paymentId) {
        var user = auth.user(token);
        history.detail(user, orderId);
        require("PASSENGER".equals(user.role()) || "ADMIN".equals(user.role()),
                403, "仅付款乘客或管理员可查看支付凭证");
        // 未知支付经核实后才入账。创建支付的时间不能作为收款时间。
        var rows = db.query("""
                SELECT p.bill_id,p.amount,p.channel,l.created_at
                FROM money_payments p JOIN money_ledger l
                  ON l.kind='INCOME' AND l.owner_id=p.driver_id AND l.reference_id=p.id AND l.delta=p.amount
                WHERE p.order_id=:order AND p.id=:payment AND p.status='SUCCESS'
                """, Map.of("order", orderId, "payment", paymentId), (rs, i) ->
                new Receipt(paymentId, Long.toString(orderId), rs.getString("bill_id"), rs.getString("channel"),
                        fen(rs.getBigDecimal("amount")), "SUCCESS", Times.rfc3339(rs.getTimestamp("created_at").toInstant())));
        require(!rows.isEmpty(), 404, "没有对应的成功支付凭证");
        return rows.getFirst();
    }

    public record Fare(String id, String orderId, String cityCode, String vehicleType, int ruleVersion,
                       String routeId, String measurementRef, long distanceMeters, BigDecimal durationSeconds,
                       long baseFen, long distanceFen, long timeFen, long adjustmentFen, long amountFen) {}

    @GetMapping("/orders/{orderId}/explanation")
    public Map<String,Object> explanation(@RequestHeader(value = "Authorization", required = false) String token,
                                          @PathVariable long orderId) {
        var order = history.detail(auth.user(token), orderId).order();
        require(order.billId() != null, 409, "行程尚未结算，请等待最终账单");
        var rows = db.queryForList("""
                SELECT q.id quote_id, q.distance_km quote_km, q.duration_minutes quote_minutes, q.amount quote_amount,
                       q.route_id, b.id bill_id, b.distance_km bill_km, b.duration_minutes bill_minutes, b.amount bill_amount,
                       r.city_code, r.vehicle_type, r.version, r.base_amount, r.included_km, r.per_km, r.per_minute,
                       m.sample_count, m.distance_m, m.duration_seconds, m.end_seq,
                       (SELECT c.revised_amount FROM ride_cases c WHERE c.order_id=b.order_id AND c.category='BILL'
                            AND c.state='CORRECTED' AND c.closed_at IS NOT NULL ORDER BY c.closed_at DESC,c.id DESC LIMIT 1) revised
                FROM fare_bills b JOIN fare_quotes q ON q.id=b.quote_id AND q.rule_id=b.rule_id
                  JOIN fare_rules r ON r.id=b.rule_id
                  LEFT JOIN ride_trip_meter m ON m.order_id=b.order_id AND m.ended_ms IS NOT NULL
                WHERE b.order_id=:order AND b.id=:bill
                """, Map.of("order",orderId, "bill",order.billId()));
        require(!rows.isEmpty(), 409, "计价快照不完整，请核对行程账单");
        Fare quote = fare(rows.getFirst(), order.id(), "quote_");
        Fare bill = fare(rows.getFirst(), order.id(), "bill_");
        return Map.of("order", order, "quote", quote, "bill", bill, "change", Map.of(
                "baseFen", bill.baseFen() - quote.baseFen(), "distanceFen", bill.distanceFen() - quote.distanceFen(),
                "timeFen", bill.timeFen() - quote.timeFen(), "adjustmentFen", bill.adjustmentFen(),
                "amountFen", bill.amountFen() - quote.amountFen()));
    }

    private static Fare fare(Map<String,Object> snapshot, String orderId, String prefix) {
        var km = (BigDecimal) snapshot.get(prefix + "km");
        var minutes = (BigDecimal) snapshot.get(prefix + "minutes");
        var amount = (BigDecimal) snapshot.get(prefix + "amount");
        boolean bill = "bill_".equals(prefix);
        var calculated = PricingService.calculate(snapshot, km, minutes);
        if (bill && snapshot.get("revised") instanceof BigDecimal adjusted)
            require(adjusted.compareTo(amount) == 0, 409, "金额与更正记录不符");
        else require(calculated.compareTo(amount) == 0, 409, "金额与计价依据不符");
        long base = fen((BigDecimal) snapshot.get("base_amount"));
        // 统一计价只在总价处舍入一次。展示时先取里程费到分，余数归时长费，确保逐项合计等于账单。
        long distance = fen(PricingService.calculate(snapshot, km, BigDecimal.ZERO)) - base;
        long total = fen(amount);
        boolean measured = bill && snapshot.get("end_seq") != null;
        String source = !bill ? "路线预估" : measured ? "轨迹采样 " + snapshot.get("sample_count") + " 点" : "历史账单";
        long meters = measured ? ((Number)snapshot.get("distance_m")).longValue() : km.movePointRight(3).longValueExact();
        BigDecimal seconds = measured ? BigDecimal.valueOf(((Number)snapshot.get("duration_seconds")).longValue())
                : minutes.multiply(BigDecimal.valueOf(60));
        return new Fare((String) snapshot.get(prefix + "id"), orderId, (String) snapshot.get("city_code"),
                (String) snapshot.get("vehicle_type"), ((Number) snapshot.get("version")).intValue(),
                (String) snapshot.get("route_id"), "订单 #" + orderId + " · " + source,
                meters, seconds, base, distance, fen(calculated) - base - distance, total - fen(calculated), total);
    }

    private static long fen(BigDecimal yuan) {
        long value = yuan.movePointRight(2).longValueExact();
        require(Math.abs(value) <= 9_007_199_254_740_991L, 409, "金额超出展示精度");
        return value;
    }
}
