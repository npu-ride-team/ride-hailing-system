package cn.npu.ride;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static cn.npu.ride.ApiError.require;

/** D domain: immutable rules, quotes and bills. Never writes order state. */
@Service
public class PricingService {
    private final JdbcTemplate db;
    private final OrderService orders;
    private final ServiceAreas areas;

    public PricingService(JdbcTemplate db, OrderService orders, ServiceAreas areas) {
        this.db = db;
        this.orders = orders;
        this.areas = areas;
    }

    public List<ServiceAreas.Area> cities(boolean admin) {
        return areas.all().stream().filter(c -> admin || c.open()).toList();
    }

    @Transactional
    public Object city(String code, String name, boolean enabled) {
        // 内部批量初始化先建城市，再写规则。对外只通过 ServiceAreas.save 发布。
        if (!enabled) {
            var area = areas.one(code);
            return areas.save(code, name, false, area.lng(), area.lat(), area.radius(), false);
        }
        if (db.queryForList("SELECT code FROM fare_cities WHERE code=? FOR UPDATE", code).isEmpty()) {
            db.update("INSERT INTO fare_cities(code,name,enabled) VALUES (?,?,TRUE)", code, name);
        } else {
            db.update("UPDATE fare_cities SET enabled=TRUE WHERE code=? AND name=?", code, name);
        }
        var area = areas.one(code);
        require(area.lng() != null && area.name().equals(name) && !area.archived(), 409, "开城前请核对城市资料和运营范围");
        return area;
    }

    public List<Map<String, Object>> rules(String city) {
        return db.queryForList("SELECT * FROM fare_rules WHERE city_code=? ORDER BY version DESC", city);
    }

    @Transactional
    public Object rule(String city, String vehicle, BigDecimal base, BigDecimal included, BigDecimal km,
        BigDecimal minute) {
        require(!db.queryForList("SELECT code FROM fare_cities WHERE code=? FOR UPDATE", city).isEmpty(), 404, "城市不存在");
        require(VehicleTypes.ALL.containsKey(vehicle), 400, "请选择可运营的车型");
        require(!areas.one(city).archived(), 409, "城市已归档，请先恢复");
        int version =
            db.queryForObject("SELECT COALESCE(MAX(version),0)+1 FROM fare_rules WHERE city_code=? AND vehicle_type=?",
                Integer.class, city, vehicle);
        db.update(
            "INSERT INTO fare_rules(city_code,vehicle_type,version,base_amount,included_km,per_km,per_minute) VALUES (?,?,?,?,?,?,?)",
            city, vehicle, version, base, included, km, minute);
        return db.queryForMap("SELECT * FROM fare_rules WHERE city_code=? AND vehicle_type=? AND version=?", city,
            vehicle, version);
    }

    static BigDecimal calculate(Map<String, Object> r, BigDecimal distance, BigDecimal minutes) {
        return ((BigDecimal)r.get("base_amount"))
            .add(distance.subtract((BigDecimal)r.get("included_km")).max(BigDecimal.ZERO)
                .multiply((BigDecimal)r.get("per_km")))
            .add(minutes.multiply((BigDecimal)r.get("per_minute"))).setScale(2, RoundingMode.HALF_UP);
    }

    public static Map<String, Object> details(Map<String, Object> r, BigDecimal distance, BigDecimal minutes) {
        var total = calculate(r, distance, minutes);
        var base = (BigDecimal)r.get("base_amount");
        var perKm = (BigDecimal)r.get("per_km");
        var extra = distance.subtract((BigDecimal)r.get("included_km")).max(BigDecimal.ZERO);
        var mileage = extra.multiply(perKm).setScale(2, RoundingMode.HALF_UP);
        return Map.of("base", base, "includedKm", r.get("included_km"), "mileage", mileage, "time",
            total.subtract(base).subtract(mileage), "total", total, "minutes", minutes, "distance", distance,
            "ruleVersion", r.get("version"), "perKm", perKm, "perMinute", r.get("per_minute"));
    }

    @Transactional
    public Object quote(long owner, String city, String vehicle, String route, BigDecimal distance,
        BigDecimal minutes) {
        return quote(owner, city, vehicle, route, distance, minutes, null);
    }

    @Transactional
    public Map<String, Object> quote(long owner, String city, String vehicle, String route, BigDecimal distance,
        BigDecimal minutes, TripRoute points) {
        if (points != null) {
            points.validate();
        }
        require(VehicleTypes.ALL.containsKey(vehicle), 400, "车型不可用");
        require(
            !db.queryForList("SELECT code FROM fare_cities WHERE code=? AND enabled=TRUE FOR UPDATE", city).isEmpty(),
            400, "城市未开通或已停用");
        require(areas.one(city).open(), 409, "请先完成城市范围和价格配置");
        areas.requireActiveType(city, vehicle);
        var rows = db.queryForList(
            "SELECT * FROM fare_rules WHERE city_code=? AND vehicle_type=? ORDER BY version DESC LIMIT 1", city,
            vehicle);
        require(!rows.isEmpty(), 400, "城市车型尚未配置价格");
        var r = rows.get(0);
        String id = UUID.randomUUID().toString();
        db.update(
            "INSERT INTO fare_quotes(id,owner_id,rule_id,route_id,distance_km,duration_minutes,amount,expires_at) VALUES (?,?,?,?,?,?,?,?)",
            id, owner, r.get("id"), route, distance, minutes, calculate(r, distance, minutes),
            java.sql.Timestamp.from(Instant.now().plusSeconds(900)));
        if (points != null) {
            db.update(
                """
                    INSERT INTO fare_quote_routes(quote_id,origin_name,destination_name,origin_lng,origin_lat,dest_lng,dest_lat)
                    VALUES (?,?,?,?,?,?,?)
                    """,
                id, points.origin(), points.destination(), points.originLng(), points.originLat(), points.destLng(),
                points.destLat());
        }
        var saved = db.queryForMap("SELECT * FROM fare_quotes WHERE id=?", id);
        saved.put("details", details(r, distance, minutes));
        return saved;
    }

    /** 结算、应收金额和收款请求同事务提交。重复提交同一组实际行程数据可安全重试。 */
    @Transactional
    public Object settleAndRequest(AuthService.User driver, long id, BigDecimal km, BigDecimal minutes) {
        AuthService.role(driver, "DRIVER");
        var rows = db.queryForList("SELECT driver_id,status FROM ride_orders WHERE id=? FOR UPDATE", id);
        require(!rows.isEmpty(), 404, "订单不存在");
        var order = rows.get(0);
        require(order.get("driver_id") instanceof Number owner && owner.longValue() == driver.id(), 403, "只能结算本人承接的订单");
        var binding = db.queryForList("SELECT quote_id FROM fare_order_quotes WHERE order_id=?", String.class, id);
        require(!binding.isEmpty(), 409, "订单没有绑定报价，请联系管理员核对");
        var bill = settle(driver, id, binding.get(0), km, minutes);
        if ("FINISHED".equals(order.get("status"))) {
            orders.action(driver, id, "request-payment");
        } else {
            require(Set.of("PAYMENT_REQUESTED", "PAID").contains(order.get("status")), 409, "当前状态不能收款");
        }
        return bill;
    }

    @Transactional
    public Object settle(AuthService.User actor, long order, String quote, BigDecimal distance, BigDecimal minutes) {
        var orders = db.queryForList("SELECT * FROM ride_orders WHERE id=? FOR UPDATE", order);
        require(!orders.isEmpty(), 404, "订单不存在");
        var o = orders.get(0);
        require(actor.role().equals("ADMIN") || (actor.role().equals("DRIVER") && o.get("driver_id") != null
            && ((Number)o.get("driver_id")).longValue() == actor.id()), 403, "只能结算本人承接的订单");
        var previous = db.queryForList("SELECT * FROM fare_bills WHERE order_id=?", order);
        if (!previous.isEmpty()) {
            var b = previous.get(0);
            require(b.get("quote_id").equals(quote) && ((BigDecimal)b.get("distance_km")).compareTo(distance) == 0
                && ((BigDecimal)b.get("duration_minutes")).compareTo(minutes) == 0, 409, "账单已生成，不能使用不同输入覆盖");
            return b;
        }
        require(Set.of("FINISHED", "PAYMENT_REQUESTED").contains(o.get("status")), 409, "行程结束后才能结算");
        var bindings = db.queryForList("SELECT quote_id FROM fare_order_quotes WHERE order_id=?", order);
        require(bindings.isEmpty() || bindings.get(0).get("quote_id").equals(quote), 409, "必须使用建单时绑定的报价");
        var qs = db.queryForList(
            "SELECT q.*,r.city_code,c.name FROM fare_quotes q JOIN fare_rules r ON q.rule_id=r.id JOIN fare_cities c ON r.city_code=c.code WHERE q.id=?",
            quote);
        require(!qs.isEmpty(), 404, "报价不存在");
        var q = qs.get(0);
        require(((Number)q.get("owner_id")).longValue() == ((Number)o.get("passenger_id")).longValue()
            && q.get("name").equals(o.get("city")), 409, "报价与订单乘客或城市不匹配");
        // Legacy orders have no quote reference. Only accept quotes created before the order,
        // valid at order creation; A must persist quoteId in the final cross-domain contract.
        var created = (java.sql.Timestamp)o.get("created_at");
        require(!created.before((java.sql.Timestamp)q.get("created_at"))
            && !created.after((java.sql.Timestamp)q.get("expires_at")), 409, "报价在订单创建时无效");
        var r = db.queryForMap("SELECT * FROM fare_rules WHERE id=?", q.get("rule_id"));
        require(db.queryForObject("SELECT COUNT(*) FROM fare_bills WHERE quote_id=?", Integer.class, quote) == 0, 409,
            "报价已用于其他订单结算");
        String id = UUID.randomUUID().toString();
        db.update(
            "INSERT INTO fare_bills(id,order_id,quote_id,rule_id,distance_km,duration_minutes,amount) VALUES (?,?,?,?,?,?,?)",
            id, order, quote, r.get("id"), distance, minutes, calculate(r, distance, minutes));
        this.orders.applyBill(order);
        return db.queryForMap("SELECT * FROM fare_bills WHERE id=?", id);
    }

    public Object bill(AuthService.User user, long order) {
        var rows = db.queryForList("SELECT * FROM ride_orders WHERE id=?", order);
        require(!rows.isEmpty(), 404, "订单不存在");
        var o = rows.get(0);
        require(
            user.role().equals("ADMIN") || ((Number)o.get("passenger_id")).longValue() == user.id()
                || (o.get("driver_id") != null && ((Number)o.get("driver_id")).longValue() == user.id()),
            403, "无权查看账单");
        var bills = db.queryForList("SELECT * FROM fare_bills WHERE order_id=?", order);
        require(!bills.isEmpty(), 404, "尚未生成账单");
        return bills.get(0);
    }
}
