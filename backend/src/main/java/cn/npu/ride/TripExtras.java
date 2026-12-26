package cn.npu.ride;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rh.common.time.Times;

import cn.npu.ride.integration.QuotedDispatchBridge;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

@RestController
@RequestMapping("/api/travel")
public class TripExtras {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final OrderService orders;
    private final OperationsAnalytics analytics;
    private final QuotedDispatchBridge dispatch;
    private final DriverEligibilityService eligibility;

    public TripExtras(JdbcTemplate db, AuthService auth, OrderService orders, OperationsAnalytics analytics,
        QuotedDispatchBridge dispatch, DriverEligibilityService eligibility) {
        this.db = db;
        this.auth = auth;
        this.orders = orders;
        this.analytics = analytics;
        this.dispatch = dispatch;
        this.eligibility = eligibility;
    }

    @GetMapping("/area")
    public Object area(@RequestHeader("Authorization") String token, @RequestParam String city) {
        var user = auth.user(token);
        var grid = analytics.snapshot(city);
        if ("DRIVER".equals(user.role())) {
            eligibility.requireEligible(user.id());
            return grid;
        }
        role(user, "PASSENGER");
        return ((List<?>)grid.get("cells")).stream().map(OperationsAnalytics.Cell.class::cast).filter(c -> c.idle() > 0)
            .map(c -> Map.of("lng", c.lng(), "lat", c.lat(), "idle", c.idle())).toList();
    }

    @GetMapping("/hall")
    public Object hall(@RequestHeader("Authorization") String token) {
        var u = auth.user(token);
        role(u, "DRIVER");
        eligibility.requireEligible(u.id());
        var types = eligibility.serviceTypes(u.id());
        if (types.isEmpty()) {
            return List.of();
        }
        var args = new ArrayList<Object>();
        args.add("" + u.id());
        args.add(System.currentTimeMillis());
        args.add(Times.toDb(Instant.now().minusSeconds(60)));
        args.addAll(types);
        return db.queryForList(
            """
                SELECT o.id,o.version,o.city,o.created_at,o.distance_km,r.vehicle_type,
                 ROUND(o.amount*(100-s.platform_rate)/100,2) AS earnings,
                 ROUND(111.32*SQRT(POWER(o.origin_lat-w.last_lat,2)+POWER((o.origin_lng-w.last_lng)*COS(RADIANS(w.last_lat)),2)),2) AS km
                FROM ride_orders o JOIN t_dispatch_recovery d ON d.order_id=o.id
                JOIN money_order_splits s ON s.order_id=o.id JOIN fare_cities c ON c.code=s.city_code
                JOIN ride_booking b ON b.order_id=o.id JOIN fare_quotes q ON q.id=b.quote_id JOIN fare_rules r ON r.id=q.rule_id
                JOIN t_driver_work_status w ON w.driver_id=?
                WHERE o.status='WAITING' AND d.until_ms>? AND c.enabled=TRUE AND w.work_status='ONLINE'
                AND w.last_fix_at>=? AND w.last_lng IS NOT NULL AND LOCATE(CONCAT('"',c.code,'"'),w.operating_city_codes)>0
                AND NOT EXISTS (SELECT 1 FROM t_dispatch_task t WHERE t.active_flag=1 AND (t.order_id=CONCAT('',o.id) OR t.driver_id=w.driver_id))
                AND NOT EXISTS (SELECT 1 FROM fare_paused_services p WHERE p.city_code=c.code AND p.vehicle_type=r.vehicle_type)
                AND r.vehicle_type IN (%s) ORDER BY km,o.id LIMIT 100
                """
                .formatted(String.join(",", Collections.nCopies(types.size(), "?"))),
            args.toArray());
    }

    @Transactional
    @PostMapping("/hall/{id}")
    public Object claim(@RequestHeader("Authorization") String token, @PathVariable long id,
        @RequestParam long version) {
        var u = auth.user(token);
        role(u, "DRIVER");
        db.queryForMap("SELECT id FROM ride_users WHERE id=? FOR UPDATE", u.id());
        orders.locked(id);
        var order = db.queryForMap("SELECT * FROM ride_orders WHERE id=?", id);
        require("WAITING".equals(order.get("status")) && ((Number)order.get("version")).longValue() == version, 409,
            "订单已变化");
        dispatch.claim(order, "" + u.id());
        return orders.action(u, id, "accept", version);
    }

    private void passenger(String token, long id) {
        var u = auth.user(token);
        role(u, "PASSENGER");
        orders.locked(id);
        var order = orders.detail(u, id);
        require(Set.of("WAITING", "ACCEPTED", "PICKING_UP", "ARRIVED", "IN_PROGRESS").contains(order.get("status")),
            409, "行程已结束");
    }

    @Transactional
    @PostMapping("/{id}/pin")
    public Object pin(@RequestHeader("Authorization") String token, @PathVariable long id,
        @RequestParam(defaultValue = "false") boolean reset) {
        var user = auth.user(token);
        orders.locked(id);
        var order = orders.detail(user, id);
        if (!Set.of("WAITING", "ACCEPTED", "PICKING_UP", "ARRIVED").contains(order.get("status"))) {
            return Map.of("required", false);
        }
        var rows = db.queryForList("SELECT * FROM ride_board_code WHERE order_id=?", id);
        if (rows.isEmpty()) {
            return Map.of("required", false);
        }
        var row = rows.getFirst();
        if ("DRIVER".equals(user.role())) {
            return Map.of("required", row.get("verified_by") == null);
        }
        role(user, "PASSENGER");
        String pin = row.get("pin").toString();
        if (reset) {
            pin = String.format(Locale.ROOT, "%04d", new java.security.SecureRandom().nextInt(10000));
            db.update("UPDATE ride_board_code SET failures=0,verified_by=NULL,pin=? WHERE order_id=?", pin, id);
        }
        return Map.of("required", true, "pin", pin);
    }

    @Transactional
    @PostMapping("/{id}/verify")
    public Object verify(@RequestHeader("Authorization") String token, @PathVariable long id,
        @RequestBody Map<String, String> input) {
        var u = auth.user(token);
        role(u, "DRIVER");
        orders.locked(id);
        require("ARRIVED".equals(orders.detail(u, id).get("status")), 409, "请先到达上车点");
        int changed = db.update("""
            UPDATE ride_board_code SET failures=failures+1,
              verified_by=CASE WHEN pin=? THEN ? ELSE NULL END
            WHERE order_id=? AND failures<5 AND verified_by IS NULL
            """, input.get("pin"), u.id(), id);
        require(changed == 1, 409, "请乘客刷新乘车码");
        return Map.of("ok",
            !db.queryForList("SELECT order_id FROM ride_board_code WHERE order_id=? AND verified_by=?", id, u.id())
                .isEmpty());
    }

    @Transactional
    @PostMapping("/{id}/share")
    public Object share(@RequestHeader("Authorization") String token, @PathVariable long id,
        @RequestParam boolean revoke) {
        passenger(token, id);
        db.update("DELETE FROM ride_share_link WHERE order_id=?", id);
        if (revoke) {
            return Map.of("revoked", true);
        }
        String secret = UUID.randomUUID().toString();
        db.update("INSERT INTO ride_share_link VALUES(?,?,?)", id, secret, System.currentTimeMillis() + 3600000);
        return Map.of("secret", secret);
    }

    @PostMapping("/shared")
    public Object shared(@RequestBody Map<String, String> body) {
        var rows = db.queryForList(
            """
                SELECT o.city,o.status,o.updated_at,l.until_ms FROM ride_share_link l JOIN ride_orders o ON o.id=l.order_id
                WHERE l.secret=? AND l.until_ms>? AND o.status IN ('WAITING','ACCEPTED','PICKING_UP','ARRIVED','IN_PROGRESS')
                """,
            body.get("secret"), System.currentTimeMillis());
        require(!rows.isEmpty(), 404, "链接已失效或行程已结束");
        return rows.getFirst();
    }

    @GetMapping("/board")
    public Object board(@RequestHeader("Authorization") String token, @RequestParam String city) {
        role(auth.user(token), "ADMIN");
        var name = db.queryForObject("SELECT name FROM fare_cities WHERE code=?", String.class, city);
        var start = java.sql.Timestamp.from(Times.startOfDay(Times.today()));
        var summary = db.queryForMap("""
            SELECT COUNT(*) AS total,COUNT(driver_id) AS matched,
              COALESCE(SUM(CASE WHEN status='PAID' THEN amount ELSE 0 END),0) AS paid,
              COUNT(CASE WHEN status='PAYMENT_REQUESTED' THEN 1 END) AS unpaid
            FROM ride_orders WHERE city=? AND created_at>=?
            """, name, start);
        var feed = db.queryForList(
            "SELECT id,status,updated_at FROM ride_orders WHERE city=? ORDER BY updated_at DESC,id DESC LIMIT 8", name);
        var warnings = db.queryForList("""
            SELECT o.id,o.status,o.updated_at FROM ride_orders o WHERE city=? AND (
             (status='WAITING' AND created_at<=?) OR
             (status IN ('PAYMENT_REQUESTED','FINISHED') AND updated_at<=?) OR
             (status='IN_PROGRESS' AND updated_at<=? AND NOT EXISTS (
              SELECT 1 FROM t_driver_location l WHERE l.order_id=CONCAT('',o.id) AND l.collected_at>=?)))
             ORDER BY updated_at LIMIT 30
            """, name, java.sql.Timestamp.from(Instant.now().minusSeconds(300)),
            java.sql.Timestamp.from(Instant.now().minusSeconds(1800)),
            java.sql.Timestamp.from(Instant.now().minusSeconds(180)), Times.toDb(Instant.now().minusSeconds(180)));
        return Map.of("summary", summary, "feed", feed, "warnings", warnings);
    }

    @GetMapping("/samples/{id}")
    public Object samples(@RequestHeader("Authorization") String token, @PathVariable long id) {
        role(auth.user(token), "ADMIN");
        return db.queryForList(
            "SELECT at_ms,meters,amount FROM ride_meter_samples WHERE order_id=? ORDER BY at_ms LIMIT 5000", id);
    }

    @GetMapping("/track/{id}")
    public Object track(@RequestHeader("Authorization") String token, @PathVariable long id) {
        role(auth.user(token), "ADMIN");
        return db.query("""
            SELECT lng,lat,collected_at FROM t_driver_location WHERE order_id=? ORDER BY collected_at,seq LIMIT 5001
            """, (r, i) -> List.of(r.getDouble(1), r.getDouble(2),
            Times.fromDb(r.getObject(3, LocalDateTime.class)).toEpochMilli()), "" + id);
    }
}
