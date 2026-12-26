package cn.npu.ride;

import java.math.BigDecimal;
import java.time.Instant;

import jakarta.validation.Valid;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import cn.npu.ride.integration.BookingRoutes;
import cn.npu.ride.integration.BookingService;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

@RestController
@RequestMapping("/api/travel/reservations")
public class Reservations {
    private final AuthService auth;
    private final JdbcTemplate db;
    private final BookingService booking;
    private final BookingRoutes routes;
    private final TransactionTemplate tx;
    private final Inbox inbox;

    public Reservations(AuthService auth, JdbcTemplate db, BookingService booking, BookingRoutes routes,
        TransactionTemplate tx, Inbox inbox) {
        this.auth = auth;
        this.db = db;
        this.booking = booking;
        this.routes = routes;
        this.tx = tx;
        this.inbox = inbox;
    }

    @GetMapping
    public Object list(@RequestHeader("Authorization") String token) {
        return db.queryForList("SELECT * FROM ride_reservation WHERE passenger_id=? ORDER BY due_ms DESC LIMIT 20",
            auth.user(token).id());
    }

    @Transactional
    @PostMapping
    public Object reserve(@RequestHeader("Authorization") String token, @RequestParam long due,
        @Valid @RequestBody BookingService.Booking b) {
        var user = auth.user(token);
        role(user, "PASSENGER");
        long delay = due - System.currentTimeMillis();
        require(delay >= 60000 && delay <= 86400000, 400, "请选择 1 分钟到 24 小时内的发单时间");
        db.queryForMap("SELECT id FROM ride_users WHERE id=? FOR UPDATE", user.id());
        var rows = db.queryForList("""
            SELECT r.city_code,q.amount FROM fare_quotes q JOIN fare_rules r ON r.id=q.rule_id
            WHERE q.id=? AND q.owner_id=? AND q.route_id=? AND r.vehicle_type=? AND q.expires_at>?
            """, b.quoteId(), user.id(), b.routeId(), b.carType(), java.sql.Timestamp.from(Instant.now()));
        require(!rows.isEmpty(), 409, "请重新预估");
        var q = rows.getFirst();
        var city = (String)q.get("city_code");
        require(routes.load(b.routeId(), city).route().expiresAt().isAfter(Instant.ofEpochMilli(due + 60000)), 409,
            "该路线将在预约前过期，请更换路线");
        require(db.queryForList("SELECT 1 FROM ride_reservation WHERE passenger_id=? AND state='PENDING'", user.id())
            .isEmpty(), 409, "已有预约，请先取消");
        require(db.queryForList("SELECT 1 FROM ride_reservation WHERE quote_id=?", b.quoteId()).isEmpty(), 409,
            "请刷新报价");
        db.update("INSERT INTO ride_reservation VALUES(?,?,?,?,?,?,?,?,?,?,'PENDING',NULL)", b.quoteId(), user.id(),
            due, b.originAddress(), b.destAddress(), city, b.carType(), b.routeId(), q.get("amount"), b.usePin());
        return list(token);
    }

    @PostMapping("/{quote}/cancel")
    public Object cancel(@RequestHeader("Authorization") String token, @PathVariable String quote) {
        require(db.update(
            "UPDATE ride_reservation SET state='CANCELLED' WHERE quote_id=? AND passenger_id=? AND state='PENDING'",
            quote, auth.user(token).id()) == 1, 409, "预约已处理，请刷新");
        return list(token);
    }

    @Scheduled(fixedDelay = 5000, initialDelay = 5000)
    public void tick() {
        for (String key : db.queryForList(
            "SELECT quote_id FROM ride_reservation WHERE state='PENDING' AND due_ms<=? ORDER BY due_ms LIMIT 20",
            String.class, System.currentTimeMillis())) {
            try {
                tx.executeWithoutResult(s -> issue(key));
            } catch (RuntimeException ex) {
                tx.executeWithoutResult(s -> {
                    if (db.update("UPDATE ride_reservation SET state='FAILED' WHERE quote_id=? AND state='PENDING'",
                        key) == 1) {
                        long id = db.queryForObject("SELECT passenger_id FROM ride_reservation WHERE quote_id=?",
                            Long.class, key);
                        inbox.send(id, "预约未发单", "预约超时、已有行程或路线与价格发生变化，请重新叫车", null);
                    }
                });
            }
        }
    }

    private void issue(String key) {
        var rows =
            db.queryForList("SELECT * FROM ride_reservation WHERE quote_id=? AND state='PENDING' FOR UPDATE", key);
        if (rows.isEmpty()) {
            return;
        }
        var r = rows.getFirst();
        require(System.currentTimeMillis() - (long)r.get("due_ms") < 120000, 409, "已错过预约时间");
        var u = auth.find((long)r.get("passenger_id"));
        String route = (String)r.get("route_id"), type = (String)r.get("vehicle");
        var q = booking.quote(u, route, (String)r.get("city_code"), type);
        require((long)q.get("amountFen") <= ((BigDecimal)r.get("ceiling_amount")).movePointRight(2).longValueExact(),
            409, "预估价上涨");
        var b = new BookingService.Booking((String)q.get("quoteId"), route, type, (String)r.get("origin_name"),
            (String)r.get("destination_name"), (boolean)r.get("use_pin"));
        long id = booking.create(u, "reserve-" + key, b).id();
        db.update("UPDATE ride_reservation SET state='SENT',order_id=? WHERE quote_id=?", id, key);
        db.update("UPDATE t_dispatch_recovery SET retry_at=? WHERE order_id=?", System.currentTimeMillis(), id);
        inbox.send(u.id(), "预约已发单", "请查看订单 #" + id + " 的匹配进度", id);
    }
}
