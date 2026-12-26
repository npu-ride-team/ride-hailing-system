package cn.npu.ride.integration;

import java.math.BigDecimal;
import java.util.Map;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rh.dispatch.domain.service.DispatchEngine;

import cn.npu.ride.AuthService.User;
import cn.npu.ride.OrderService;
import cn.npu.ride.PricingService;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

@Service
public class BookingService {
    private final JdbcTemplate db;
    private final OrderService orders;
    private final PricingService pricing;
    private final BookingRoutes routes;
    private final DispatchEngine engine;
    private final QuotedDispatchBridge bridge;

    public BookingService(JdbcTemplate db, OrderService orders, PricingService pricing, BookingRoutes routes,
        DispatchEngine engine, QuotedDispatchBridge bridge) {
        this.bridge = bridge;
        this.db = db;
        this.orders = orders;
        this.pricing = pricing;
        this.routes = routes;
        this.engine = engine;
    }

    public record Booking(@NotBlank @Size(max = 36) String quoteId, @NotBlank String routeId, @NotBlank String carType,
        @NotBlank @Size(max = 120) String originAddress, @NotBlank @Size(max = 120) String destAddress,
        boolean usePin) {
        public Booking(String q, String r, String t, String a, String b) {
            this(q, r, t, a, b, false);
        }
    }

    public record Created(long id, boolean replay) {
    }

    public Map<String, Object> quote(User user, String routeId, String city, String type) {
        role(user, "PASSENGER");
        var r = routes.load(routeId, city);
        var q = (Map<?, ?>)pricing.quote(user.id(), city, type, routeId, r.km(), r.minutes());
        return Map.of("quoteId", q.get("id"), "amountFen",
            ((BigDecimal)q.get("amount")).movePointRight(2).longValueExact(), "expiresAt", q.get("expires_at"),
            "routeId", routeId, "carType", type, "details", q.get("details"));
    }

    @Transactional
    public Created create(User user, String key, Booking b) {
        role(user, "PASSENGER");
        require(key != null && !key.isBlank() && key.length() <= 80, 400, "请提供有效的 Idempotency-Key");
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, user.id());
        var rows = db.queryForList("""
            SELECT q.*,r.city_code,r.vehicle_type FROM fare_quotes q JOIN fare_rules r ON r.id=q.rule_id
            WHERE q.id=? AND q.owner_id=?
            """, b.quoteId(), user.id());
        require(!rows.isEmpty(), 404, "未找到本人的报价");
        var q = rows.get(0);
        require(q.get("route_id").equals(b.routeId()) && q.get("vehicle_type").equals(b.carType()), 409, "报价与路线或车型不一致");
        var prior = db.queryForList("""
            SELECT o.*,b.quote_id FROM ride_booking b JOIN ride_orders o ON o.id=b.order_id
            WHERE b.passenger_id=? AND (b.request_key=? OR b.quote_id=?)
            """, user.id(), key, b.quoteId());
        if (!prior.isEmpty()) {
            var old = prior.get(0);
            require(prior.size() == 1 && old.get("quote_id").equals(b.quoteId())
                && old.get("origin_name").equals(b.originAddress())
                && old.get("destination_name").equals(b.destAddress()), 409, "重复建单参数不一致");
            return new Created(((Number)old.get("id")).longValue(), true);
        }
        require(db.queryForList("SELECT order_id FROM fare_order_quotes WHERE quote_id=?", b.quoteId()).isEmpty(), 409,
            "报价已被其他订单使用");
        var created = orders.createQuoted(user, b.quoteId(), b.originAddress(), b.destAddress(), key);
        if (b.usePin()) {
            db.update("INSERT INTO ride_board_code(order_id,pin) VALUES(?,?)", created.get("id"),
                String.format(java.util.Locale.ROOT, "%04d", new java.security.SecureRandom().nextInt(10000)));
        }
        return new Created(((Number)created.get("id")).longValue(), false);
    }

    @Transactional
    public void renew(User user, long id) {
        role(user, "PASSENGER");
        orders.locked(id);
        var order = orders.detail(user, id);
        require("WAITING".equals(order.get("status")), 409, "仅待接订单可派单");
        bridge.schedule(id);
    }

    public boolean billed(long id) {
        return !db.queryForList("SELECT id FROM fare_bills WHERE order_id=?", id).isEmpty();
    }

    // 单独事务，未匹配到司机仍保留原单；与取消共用同一把订单行锁。
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void dispatch(User user, long id) {
        role(user, "PASSENGER");
        orders.locked(id);
        var o = orders.detail(user, id);
        require("WAITING".equals(o.get("status")), 409, "仅待接订单可派单");
        var rows = db.queryForList("""
            SELECT b.*,r.city_code FROM ride_booking b JOIN fare_quotes q ON q.id=b.quote_id
            JOIN fare_rules r ON r.id=q.rule_id WHERE b.order_id=?
            """, id);
        require(!rows.isEmpty(), 409, "订单缺少路线快照");
        var b = rows.get(0);
        engine.createTask(new DispatchEngine.CreateCommand(Long.toString(id), ((Number)o.get("version")).longValue(),
            b.get("city_code").toString(), Long.toString(user.id()), ((Number)o.get("origin_lng")).doubleValue(),
            ((Number)o.get("origin_lat")).doubleValue(), o.get("origin_name").toString(),
            ((Number)o.get("dest_lng")).doubleValue(), ((Number)o.get("dest_lat")).doubleValue(),
            o.get("destination_name").toString(), ((Number)b.get("distance_meters")).intValue(),
            ((Number)b.get("duration_seconds")).intValue(),
            ((BigDecimal)o.get("amount")).movePointRight(2).longValueExact(), null));
    }
}
