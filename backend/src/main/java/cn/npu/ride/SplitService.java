package cn.npu.ride;

import cn.npu.ride.AuthService.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

/** 费率以百分数保存。订单锁定分账比例，支付及每笔成功退款分别留存金额。 */
@Service
public class SplitService {
    private static final BigDecimal DEFAULT_RATE = new BigDecimal("20.00");
    private final JdbcTemplate db;
    private final AuthService auth;

    public SplitService(JdbcTemplate db, AuthService auth) {
        this.db = db;
        this.auth = auth;
    }

    public record Rate(String cityCode, String vehicleType, BigDecimal platformRate, boolean configured) {}

    @Transactional(readOnly = true)
    public List<Rate> rates(User admin, String cityCode) {
        role(admin, "ADMIN");
        boolean all = cityCode == null || cityCode.isBlank();
        var args = all ? new Object[0] : new Object[]{cityCode};
        var configured = new HashMap<String, Map<String, BigDecimal>>();
        db.query("""
                SELECT c.code,s.vehicle_type,s.platform_rate
                FROM fare_cities c LEFT JOIN money_split_rates s ON s.city_code=c.code
                """ + (all ? "" : " WHERE c.code=?"), rs -> {
            var byType = configured.computeIfAbsent(rs.getString(1), key -> new HashMap<>());
            if (rs.getString(2) != null) byType.put(rs.getString(2), rs.getBigDecimal(3));
        }, args);
        require(all || !configured.isEmpty(), 404, "城市不存在");
        var result = new ArrayList<Rate>();
        for (var city : configured.keySet().stream().sorted().toList()) {
            var byType = configured.get(city);
            for (var type : VehicleTypes.ORDERED)
                result.add(new Rate(city, type, byType.getOrDefault(type, DEFAULT_RATE), byType.containsKey(type)));
        }
        return result;
    }

    @Transactional
    public Rate saveRate(User admin, String cityCode, String vehicleType, BigDecimal platformRate, String password) {
        role(admin, "ADMIN");
        require(cityCode != null && cityCode.matches("[A-Z0-9_]{2,20}"), 400, "城市编码无效");
        require(vehicleType != null && VehicleTypes.ALL.containsKey(vehicleType), 400, "车型无效");
        require(platformRate != null && platformRate.scale() <= 2 && platformRate.signum() >= 0
                && platformRate.compareTo(BigDecimal.valueOf(100)) <= 0, 400, "平台分成比例应在 0 到 100 之间，最多两位小数");
        auth.verifyPassword(admin.id(), password);
        require(!db.queryForList("SELECT code FROM fare_cities WHERE code=? FOR UPDATE", cityCode).isEmpty(),
                404, "城市不存在");
        require(db.queryForList("SELECT city_code FROM fare_areas WHERE city_code=? AND archived=TRUE FOR UPDATE",
                cityCode).isEmpty(), 409, "城市已归档，请先恢复");
        BigDecimal rate = platformRate.setScale(2);
        db.update("""
                INSERT INTO money_split_rates(city_code,vehicle_type,platform_rate,actor_id) VALUES (?,?,?,?)
                ON DUPLICATE KEY UPDATE platform_rate=?,actor_id=?,updated_at=CURRENT_TIMESTAMP
                """, cityCode, vehicleType, rate, admin.id(), rate, admin.id());
        return new Rate(cityCode, vehicleType, rate, true);
    }

    /** 建单和调价先锁同一城市，再做当前读。重复建单由订单域直接返回原单。 */
    void snapshot(long orderId, String city, String vehicle) {
        var rates = db.queryForList("""
                SELECT platform_rate FROM money_split_rates WHERE city_code=? AND vehicle_type=? FOR UPDATE
                """, BigDecimal.class, city, vehicle);
        db.update("""
                INSERT INTO money_order_splits(order_id,city_code,vehicle_type,platform_rate) VALUES (?,?,?,?)
                """, orderId, city, vehicle, rates.isEmpty() ? DEFAULT_RATE : rates.getFirst());
    }

    record Shares(BigDecimal platform, BigDecimal driver) {}

    static Shares split(BigDecimal gross, BigDecimal rate) {
        var platform = gross.multiply(rate).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
        return new Shares(platform, gross.subtract(platform));
    }

    Shares recordPayment(String paymentId, long orderId, BigDecimal gross) {
        var rates = db.queryForList("SELECT platform_rate FROM money_order_splits WHERE order_id=?",
                BigDecimal.class, orderId);
        BigDecimal rate = rates.isEmpty() ? BigDecimal.ZERO : rates.getFirst();
        var shares = split(gross, rate);
        db.update("""
                INSERT INTO money_payment_splits(payment_id,platform_rate,platform_amount,driver_amount)
                VALUES (?,?,?,?)
                """, paymentId, rate, shares.platform(), shares.driver());
        return shares;
    }

    record Proof(boolean recorded, boolean valid, BigDecimal driver) {}

    /** 只有旧订单可以沿用无分账流水的全额入账证据。 */
    Proof paymentProof(String paymentId) {
        return db.queryForObject("""
                SELECT p.amount,o.platform_rate AS locked_rate,s.platform_rate,s.platform_amount,s.driver_amount
                FROM money_payments p LEFT JOIN money_order_splits o ON o.order_id=p.order_id
                LEFT JOIN money_payment_splits s ON s.payment_id=p.id WHERE p.id=?
                """, (rs, n) -> {
            var rate = rs.getBigDecimal("locked_rate");
            var gross = rs.getBigDecimal("amount");
            var saved = rs.getBigDecimal("platform_rate");
            if (saved == null) return new Proof(false, rate == null, gross);
            var expected = split(gross, saved);
            boolean valid = saved.compareTo(rate == null ? BigDecimal.ZERO : rate) == 0
                    && expected.platform().compareTo(rs.getBigDecimal("platform_amount")) == 0
                    && expected.driver().compareTo(rs.getBigDecimal("driver_amount")) == 0;
            return new Proof(true, valid, expected.driver());
        }, paymentId);
    }

    /** 只在成功时分摊尾差。按完成顺序对累计退款取整，驳回、挂起和重试均不提前占用尾差。 */
    private static Shares incrementalRefund(BigDecimal paidBack, BigDecimal value, BigDecimal rate) {
        BigDecimal platform = split(paidBack.add(value), rate).platform().subtract(split(paidBack, rate).platform());
        return new Shares(platform, value.subtract(platform));
    }

    Shares refundShares(String paymentId, BigDecimal value) {
        var totals = db.queryForMap("""
                SELECT COALESCE(s.platform_rate,0) AS rate,COALESCE(SUM(r.amount),0) AS refunded,
                       COALESCE(SUM(x.platform_amount),0) AS reversed
                FROM money_payments p LEFT JOIN money_payment_splits s ON s.payment_id=p.id
                LEFT JOIN money_refunds r ON r.payment_id=p.id AND r.status='SUCCESS'
                LEFT JOIN money_refund_splits x ON x.refund_id=r.id
                WHERE p.id=? GROUP BY p.id,s.platform_rate
                """, paymentId);
        var refunded = (BigDecimal)totals.get("refunded");
        var rate = (BigDecimal)totals.get("rate");
        require(split(refunded, rate).platform().compareTo((BigDecimal)totals.get("reversed")) == 0,
                409, "已退款分账金额不符，请先核对账务");
        return incrementalRefund(refunded, value, rate);
    }

    void recordRefund(String refundId, Shares shares) {
        db.update("INSERT INTO money_refund_splits(refund_id,platform_amount,driver_amount) VALUES (?,?,?)",
                refundId, shares.platform(), shares.driver());
    }

    /** 同一次支付的所有在途退款合并计算司机占款，避免逐笔取整导致多冻或少冻一分。 */
    BigDecimal reserved(long driverId) {
        return db.query("""
                SELECT COALESCE(s.platform_rate,0) AS rate,
                       SUM(CASE WHEN r.status='SUCCESS' THEN r.amount ELSE 0 END) AS refunded,
                       SUM(CASE WHEN r.status='PENDING' THEN r.amount ELSE 0 END) AS pending
                FROM money_refunds r JOIN money_payments p ON p.id=r.payment_id
                LEFT JOIN money_payment_splits s ON s.payment_id=p.id
                WHERE p.driver_id=? AND r.status IN ('SUCCESS','PENDING')
                GROUP BY p.id,s.platform_rate HAVING SUM(CASE WHEN r.status='PENDING' THEN 1 ELSE 0 END)>0
                """, (rs, n) -> incrementalRefund(rs.getBigDecimal("refunded"), rs.getBigDecimal("pending"),
                rs.getBigDecimal("rate")).driver(), driverId).stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
