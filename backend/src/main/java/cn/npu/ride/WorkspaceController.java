package cn.npu.ride;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rh.common.geo.GeoMath;
import com.rh.common.time.Times;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

@RestController
@RequestMapping("/api")
public class WorkspaceController {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final Inbox inbox;
    private final ServiceAreas areas;
    private final GuideService guideService;
    private final FinanceRevenue revenue;
    private final Clock clock;

    public WorkspaceController(JdbcTemplate db, AuthService auth, Inbox inbox, ServiceAreas areas,
        FinanceRevenue revenue, Clock clock, GuideService guideService) {
        this.db = db;
        this.auth = auth;
        this.inbox = inbox;
        this.areas = areas;
        this.revenue = revenue;
        this.clock = clock;
        this.guideService = guideService;
    }

    @GetMapping("/inbox")
    public Object messages(@RequestHeader("Authorization") String a, @RequestParam(required = false) Long before,
        @RequestParam(defaultValue = "false") boolean unread, @RequestParam(defaultValue = "20") int size,
        @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "ALL") String category,
        @RequestParam MultiValueMap<String, String> params) {
        return inbox.page(auth.user(a).id(), before, unread, size, q, category, inboxOrderId(params));
    }

    @PostMapping("/inbox/{id}/read")
    public Object read(@RequestHeader("Authorization") String a, @PathVariable long id,
        @RequestParam(defaultValue = "false") boolean through, @RequestParam(defaultValue = "") String q,
        @RequestParam(defaultValue = "ALL") String category, @RequestParam MultiValueMap<String, String> params) {
        return Map.of("count", inbox.read(auth.user(a).id(), id, through, q, category, inboxOrderId(params)));
    }

    // Distinguish a missing filter from an empty or repeated one before a bulk update.
    private static Long inboxOrderId(MultiValueMap<String, String> params) {
        require(!params.containsKey("orderId[]"), 400, "请只输入一个订单号");
        var values = params.get("orderId");
        if (values == null) {
            return null;
        }
        require(values.size() == 1, 400, "请只输入一个订单号");
        String value = values.get(0);
        require(value != null && value.matches("[0-9]+"), 400, "订单号必须是正整数");
        try {
            long id = Long.parseLong(value);
            require(id > 0, 400, "订单号必须是正整数");
            return id;
        } catch (NumberFormatException ex) {
            throw new ApiError.Failure(400, "订单号超出有效范围");
        }
    }

    public record Guide(Long id, @NotBlank @Size(max = 32) String category, @NotBlank @Size(max = 90) String title,
        @NotBlank @Size(max = 5000) String content, boolean faq, boolean published, int revision) {
    }

    @GetMapping("/guides")
    public Object guides(@RequestHeader("Authorization") String a, @RequestParam(defaultValue = "") String q,
        @RequestParam(defaultValue = "") String category, @RequestParam(defaultValue = "false") boolean faq,
        @RequestParam(defaultValue = "0") int page) {
        boolean admin = "ADMIN".equals(auth.user(a).role());
        return guideService.list(admin, q, category, faq, page);
    }

    @PostMapping("/guides")
    public Object saveGuide(@RequestHeader("Authorization") String a, @Valid @RequestBody Guide g) {
        var actor = auth.user(a);
        role(actor, "ADMIN");
        return guideService.save(actor.id(), g);
    }

    @DeleteMapping("/guides/{id}")
    public Object removeGuide(@RequestHeader("Authorization") String a, @PathVariable long id,
        @RequestParam int revision) {
        role(auth.user(a), "ADMIN");
        return guideService.delete(id, revision);
    }

    private long rider(String a) {
        var actor = auth.user(a);
        role(actor, "PASSENGER");
        return actor.id();
    }

    public record Place(@NotBlank @Size(max = 18) String label, @NotBlank @Size(max = 20) String city,
        @NotBlank @Size(max = 120) String address, @NotNull Double lng, @NotNull Double lat) {
    }

    @GetMapping("/places")
    public Object places(@RequestHeader("Authorization") String a) {
        return db.queryForList("""
            SELECT id,label,city_code,address,lng,lat FROM ride_places p
            LEFT JOIN ride_place_priority s ON p.id=s.place_id
            WHERE owner_id=? ORDER BY COALESCE(s.priority,99),id
            """, rider(a));
    }

    public record PlaceLabel(@NotBlank @Size(max = 18) String label) {
    }

    @PutMapping("/places/{id}")
    @Transactional
    public Object rename(@RequestHeader("Authorization") String a, @PathVariable long id,
        @Valid @RequestBody PlaceLabel input) {
        long owner = rider(a);
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, owner);
        String label = input.label().strip();
        require(db.queryForList("SELECT id FROM ride_places WHERE owner_id=? AND label=? AND id<>?", owner, label, id)
            .isEmpty(), 409, "地址名称已存在");
        require(db.update("UPDATE ride_places SET label=? WHERE id=? AND owner_id=?", label, id, owner) == 1, 404,
            "找不到该地址");
        return Map.of("saved", true);
    }

    @PutMapping("/places/order")
    @Transactional
    public Object reorder(@RequestHeader("Authorization") String a, @RequestBody List<Long> ids) {
        long owner = rider(a);
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, owner);
        var places = db.queryForList("SELECT id FROM ride_places WHERE owner_id=? FOR UPDATE", Long.class, owner);
        require(ids.size() == places.size() && ids.containsAll(places), 409, "地址已变化，请刷新");
        for (int i = 0; i < ids.size(); i++) {
            db.update("DELETE FROM ride_place_priority WHERE place_id=?", ids.get(i));
            db.update("INSERT INTO ride_place_priority(place_id,priority) VALUES (?,?)", ids.get(i), i);
        }
        return Map.of("saved", true);
    }

    @PostMapping("/places")
    @Transactional
    public Object savePlace(@RequestHeader("Authorization") String a, @Valid @RequestBody Place p) {
        long id = rider(a);
        var area = areas.one(p.city());
        require(area.open() && GeoMath.distanceMeters(area.lng(), area.lat(), p.lng(), p.lat()) <= area.radius(), 400,
            "地址不在已开通城市范围内");
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, id);
        String label = p.label().strip();
        if (db.queryForList("SELECT id FROM ride_places WHERE owner_id=? AND label=?", id, label).isEmpty()) {
            require(db.queryForObject("SELECT COUNT(*) FROM ride_places WHERE owner_id=?", Long.class, id) < 20, 409,
                "最多保存20个常用地址");
            db.update("INSERT INTO ride_places(owner_id,label,city_code,address,lng,lat) VALUES (?,?,?,?,?,?)", id,
                label, p.city(), p.address(), p.lng(), p.lat());
        } else {
            db.update("UPDATE ride_places SET city_code=?,address=?,lng=?,lat=? WHERE owner_id=? AND label=?", p.city(),
                p.address(), p.lng(), p.lat(), id, label);
        }
        return Map.of("saved", true);
    }

    @DeleteMapping("/places/{id}")
    public Object removePlace(@RequestHeader("Authorization") String a, @PathVariable long id) {
        require(db.update("DELETE FROM ride_places WHERE id=? AND owner_id=?", id, rider(a)) == 1, 404, "找不到该地址");
        return Map.of("deleted", true);
    }

    @GetMapping("/operations")
    public Object overview(@RequestHeader("Authorization") String a, @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "0") int issuePage) {
        role(auth.user(a), "ADMIN");
        require(page >= 0 && issuePage >= 0 && page < 100000 && issuePage < 100000, 400, "无效页码");
        var now = clock.instant();
        var today = now.atZone(Times.ZONE).toLocalDate();
        var from = Timestamp.from(Times.startOfDay(today));
        var end = Timestamp.from(now);
        var stats = db.queryForMap("""
            SELECT COUNT(*) AS total,COALESCE(SUM(CASE WHEN status='CANCELLED' THEN 1 ELSE 0 END),0) AS cancelled
            FROM ride_orders WHERE created_at>=? AND created_at<=?
            """, from, end);
        // 与派单监控采用相同的出车状态。在线空闲不代表满足某一单的派单条件。
        stats.putAll(db.queryForMap("""
            SELECT COUNT(*) AS online,COUNT(CASE WHEN work_status='BUSY' THEN 1 END) AS busy
            FROM t_driver_work_status WHERE work_status IN ('ONLINE','BUSY')
            """));
        stats.putAll(db.queryForMap("""
            SELECT COUNT(CASE WHEN status='WAITING' THEN 1 END) AS waiting,
                   COUNT(CASE WHEN status='PAYMENT_REQUESTED' THEN 1 END) AS unpaid,
                   COUNT(CASE WHEN (status='WAITING' AND created_at<=?) OR
                     (status IN ('PAYMENT_REQUESTED','FINISHED') AND updated_at<=?) THEN 1 END) AS warnings
            FROM ride_orders WHERE status IN ('WAITING','PAYMENT_REQUESTED','FINISHED')
            """, Timestamp.from(now.minusSeconds(300)), Timestamp.from(now.minusSeconds(1800))));
        stats.put("reviews",
            db.queryForObject("SELECT COUNT(*) FROM driver_applications WHERE state='PENDING'", Long.class));
        stats.put("withdrawals",
            db.queryForObject("SELECT COUNT(*) FROM money_withdrawals WHERE status='PENDING'", Long.class));
        stats.put("issues", db.queryForObject("SELECT COUNT(*) FROM ride_cases WHERE state='OPEN'", Long.class));
        // 与资金报表共用入账日和分账口径，成交额包含司机及平台两部分。
        var week = revenue.days(null, 7, today);
        var amounts = week.get(today);
        var trend = new ArrayList<Map<String, Object>>();
        week.forEach((day, money) -> trend
            .add(Map.of("day", day.toString(), "paid", money.paid(), "payments", money.payments())));
        stats.put("gross", amounts.paid());
        stats.put("refunded", amounts.refunded());
        stats.put("platform_net", amounts.platform().subtract(amounts.platformRefund()));
        var alerts = db.queryForList("""
            SELECT id,status,origin_name,destination_name,updated_at FROM ride_orders
            WHERE (status='WAITING' AND created_at<=?) OR
                  (status IN ('PAYMENT_REQUESTED','FINISHED') AND updated_at<=?)
            ORDER BY updated_at,id LIMIT 16 OFFSET ?
            """, Timestamp.from(now.minusSeconds(300)), Timestamp.from(now.minusSeconds(1800)), page * 15);
        var cases = db.queryForList("""
            SELECT id,order_id,category,note,created_at FROM ride_cases WHERE state='OPEN'
            ORDER BY id LIMIT 16 OFFSET ?
            """, issuePage * 15);
        return Map.of("stats", stats, "alerts", alerts, "cases", cases, "trend", trend, "asOf", now);
    }
}
