package cn.npu.ride;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.ride.ApiError.require;

@RestController
@RequestMapping("/api/personal")
public class PersonalCenter {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final Clock clock;

    public PersonalCenter(JdbcTemplate db, AuthService auth, Clock clock) {
        this.db = db;
        this.auth = auth;
        this.clock = clock;
    }

    public record Settings(@NotNull @Pattern(regexp = "|男|女|不公开") String gender, @PastOrPresent LocalDate birthday,
        @NotNull @Size(max = 20) String homeCity, @NotNull @Size(max = 50) String signature,
        @NotNull @Pattern(regexp = "|ECONOMY|STANDARD|PREMIUM") String carType,
        @NotNull @Size(max = 4) List<@NotNull @Pattern(regexp = "安静乘车|希望开空调|行李较多|需要后备箱") String> wishes,
        String nickname, boolean voiceAlert, boolean soundAlert, @Pattern(regexp = "0|13|12") String routeMode,
        @Pattern(regexp = "NEAR|RECENT") String orderSort) {
    }

    @GetMapping
    public Object details(@RequestHeader("Authorization") String token) {
        var user = auth.user(token);
        var result = new LinkedHashMap<String, Object>();
        result.put("profile",
            db.queryForMap(
                """
                    SELECT i.registered_at,i.email,p.gender,p.birthday,p.home_city,p.signature,p.car_type,p.wishes,p.voice_alert,
                           p.sound_alert,p.route_mode,p.order_sort
                    FROM ride_users u LEFT JOIN ride_identity i ON u.id=i.user_id
                    LEFT JOIN ride_personal p ON u.id=p.user_id WHERE u.id=?
                    """,
                user.id()));
        result.put("cities", db.queryForList("SELECT code,name FROM fare_cities WHERE enabled=TRUE ORDER BY name"));
        if ("DRIVER".equals(user.role())) {
            result.put("driver", db.queryForMap("""
                SELECT CASE WHEN a.state='APPROVED' THEN a.real_name END AS display_name,
                       a.identity_expiry,a.licence_expiry,a.registration_expiry,
                       e.plate_no,e.vehicle_type,v.brand,v.model,v.color,c.name AS city
                FROM ride_users u LEFT JOIN driver_applications a ON u.id=a.driver_id
                LEFT JOIN driver_eligibility e ON u.id=e.driver_id
                LEFT JOIN ride_vehicles v ON e.plate_no=v.plate_no AND v.archived=FALSE
                LEFT JOIN fare_cities c ON c.code=v.city_code WHERE u.id=?
                """, user.id()));
        }
        return result;
    }

    @PutMapping
    @Transactional
    public Object save(@RequestHeader("Authorization") String token, @Valid @RequestBody Settings s) {
        var user = auth.user(token);
        boolean rider = "PASSENGER".equals(user.role());
        require(!"ADMIN".equals(user.role()), 403, "管理员请使用联系方式设置");
        require(rider ? !s.voiceAlert() && !s.soundAlert() : s.wishes().isEmpty() && s.carType().isEmpty(), 400,
            "偏好与账号身份不符");
        require(s.signature().codePoints().noneMatch(Character::isISOControl), 400, "签名不能包含控制字符");
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, user.id());
        require(s.homeCity().isEmpty()
            || !db.queryForList("SELECT code FROM fare_cities WHERE code=? AND enabled=TRUE", s.homeCity()).isEmpty(),
            400, "请选择已开通的城市");
        if (s.nickname() != null && !s.nickname().equals(user.nickname())) {
            auth.updateNickname(user, s.nickname());
        }
        db.update("DELETE FROM ride_personal WHERE user_id=?", user.id());
        db.update(
            """
                INSERT INTO ride_personal(user_id,gender,birthday,home_city,signature,car_type,wishes,voice_alert,sound_alert,route_mode,order_sort)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """,
            user.id(), s.gender(), s.birthday(), s.homeCity(), s.signature().strip(), s.carType(),
            String.join("、", new LinkedHashSet<>(s.wishes())), s.voiceAlert(), s.soundAlert(), s.routeMode(),
            s.orderSort());
        return Map.of("saved", true);
    }

    @GetMapping("/orders/{id}/wishes")
    public Object wishes(@RequestHeader("Authorization") String token, @PathVariable long id) {
        var user = auth.user(token);
        AuthService.role(user, "DRIVER");
        var rows = db.queryForList("""
            SELECT COALESCE(w.wishes,'') FROM ride_orders o LEFT JOIN ride_order_wishes w ON w.order_id=o.id
            WHERE o.id=? AND o.driver_id=? AND o.status IN ('ACCEPTED','PICKING_UP','ARRIVED','IN_PROGRESS')
            """, String.class, id, user.id());
        require(!rows.isEmpty(), 404, "找不到进行中的行程");
        var routes = db.queryForList("""
            SELECT c.strategy FROM ride_booking b JOIN fare_quotes q ON q.id=b.quote_id
            JOIN t_route_cache c ON c.route_id=q.route_id WHERE b.order_id=?
            """, String.class, id);
        return Map.of("wishes", rows.getFirst(), "strategy",
            routes.isEmpty() ? "0" : Objects.toString(routes.getFirst(), "0"));
    }

    @GetMapping("/stats")
    public Object stats(@RequestHeader("Authorization") String token, @RequestParam(defaultValue = "all") String period,
        @RequestParam(defaultValue = "all") String source) {
        var user = auth.user(token);
        boolean driver = "DRIVER".equals(user.role());
        require(driver || "PASSENGER".equals(user.role()), 403, "仅供本人查询行程");
        String owner = driver ? "o.driver_id=?" : "o.passenger_id=?";
        var now = LocalDateTime.now(clock.withZone(ZoneId.of("Asia/Shanghai")));
        var today = now.toLocalDate();
        var from = switch (period) {
            case "day" -> today;
            case "week" -> today.minusDays(today.getDayOfWeek().getValue() - 1);
            case "month" -> today.withDayOfMonth(1);
            case "year" -> today.withDayOfYear(1);
            case "all" -> LocalDate.of(1970, 1, 1);
            default -> throw new ApiError.Failure(400, "统计周期无效");
        };
        String marker = "EXISTS (SELECT 1 FROM ride_simulations sim WHERE sim.order_id=o.id)";
        owner += switch (source) {
            case "all" -> "";
            case "demo" -> " AND " + marker;
            case "normal" -> " AND NOT " + marker;
            default -> throw new ApiError.Failure(400, "订单来源无效");
        };
        String ledgerOwner = owner;
        owner += " AND o.created_at>='" + from + "'";
        String completed = owner + " AND o.status IN ('FINISHED','PAYMENT_REQUESTED','PAID')";
        var result = new LinkedHashMap<String, Object>();
        result.put("days",
            db.queryForList(
                "SELECT CAST(o.created_at AS DATE) AS travel_day,COUNT(*) AS trips FROM ride_orders o WHERE "
                    + completed + " GROUP BY CAST(o.created_at AS DATE) ORDER BY travel_day",
                user.id()));
        result.put("hours",
            db.queryForList("SELECT HOUR(o.created_at) AS hh,COUNT(*) AS trips FROM ride_orders o WHERE " + completed
                + " GROUP BY HOUR(o.created_at) ORDER BY trips DESC,hh", user.id()));
        result.put("popular",
            db.queryForList("SELECT o.destination_name AS place,COUNT(*) AS trips FROM ride_orders o WHERE " + completed
                + " GROUP BY o.destination_name ORDER BY trips DESC,place LIMIT 3", user.id()));
        result.put("recent", db.queryForList("SELECT o.id,o.origin_name,o.destination_name,o.created_at,o.status,"
            + marker + " AS demo FROM ride_orders o WHERE " + owner + " ORDER BY o.id DESC LIMIT 3", user.id()));
        result.put("totals", db.queryForMap("""
            SELECT COUNT(*) AS trips,COUNT(b.distance_km) AS measured,
                   SUM(b.distance_km) AS km,MAX(b.distance_km) AS longest,SUM(b.duration_minutes) AS minutes,
                   AVG(r.rating) AS rating,COUNT(r.rating) AS ratings
            FROM ride_orders o LEFT JOIN fare_bills b ON b.order_id=o.id
            LEFT JOIN ride_reviews r ON r.order_id=o.id WHERE """ + " " + completed, user.id()));
        result.put("cities", db.queryForList("""
            SELECT o.city,COALESCE(c.name,o.city) AS city_name,a.lng,a.lat,COUNT(*) AS trips
            FROM ride_orders o LEFT JOIN fare_cities c ON c.code=o.city
            LEFT JOIN fare_areas a ON a.city_code=o.city WHERE
            """ + completed + " GROUP BY o.city,c.name,a.lng,a.lat ORDER BY trips DESC,o.city", user.id()));
        var first = YearMonth.now(clock.withZone(ZoneId.of("Asia/Shanghai"))).minusMonths(5);
        result.put("firstMonth", first.toString());
        result.put("trend", db.queryForList("""
            SELECT YEAR(o.created_at) AS yy,MONTH(o.created_at) AS mm,COUNT(*) AS trips FROM ride_orders o WHERE
            """ + completed + " AND o.created_at>=? GROUP BY YEAR(o.created_at),MONTH(o.created_at)", user.id(),
            first.atDay(1).atStartOfDay()));
        if (driver) {
            result.put("assigned",
                db.queryForObject("SELECT COUNT(*) FROM ride_orders o WHERE " + owner, Long.class, user.id()));
            result.put("cancelled",
                db.queryForObject("SELECT COUNT(*) FROM ride_orders o WHERE " + owner + " AND o.status='CANCELLED'",
                    Long.class, user.id()));
            result.put("stars",
                db.queryForList(
                    "SELECT r.rating,COUNT(*) AS n FROM ride_reviews r JOIN ride_orders o ON r.order_id=o.id WHERE "
                        + completed + " GROUP BY r.rating ORDER BY r.rating DESC",
                    user.id()));
            result.put("earnings", db.queryForList("""
                SELECT CAST(l.created_at AS DATE) AS earned_day,SUM(l.delta) AS amount
                FROM money_ledger l
                LEFT JOIN money_refunds f ON f.id=l.reference_id AND l.kind='REFUND_DEBIT'
                JOIN money_payments p ON p.id=COALESCE(f.payment_id,l.reference_id) AND p.driver_id=l.owner_id
                JOIN ride_orders o ON o.id=p.order_id
                WHERE l.kind IN ('INCOME','REFUND_DEBIT') AND p.status='SUCCESS' AND l.created_at>=? AND
                """ + ledgerOwner + " GROUP BY CAST(l.created_at AS DATE) ORDER BY earned_day DESC",
                from.atStartOfDay(), user.id()));
            var start = from.atStartOfDay();
            var durations = db.query(
                "SELECT started_at,ended_at FROM t_driver_online_duration WHERE driver_id=? AND (ended_at IS NULL OR ended_at>=?)",
                (rs, i) -> {
                    var a = rs.getTimestamp(1).toLocalDateTime();
                    var b = rs.getTimestamp(2);
                    return Math.max(0, Duration
                        .between(a.isBefore(start) ? start : a, b == null ? now : b.toLocalDateTime()).getSeconds());
                }, Long.toString(user.id()), start);
            result.put("seconds", durations.stream().mapToLong(Long::longValue).sum());
            result.put("currentSeconds",
                db.query("SELECT started_at FROM t_driver_online_duration WHERE driver_id=? AND ended_at IS NULL",
                    (rs, i) -> Math.max(0, Duration.between(rs.getTimestamp(1).toLocalDateTime(), now).getSeconds()),
                    Long.toString(user.id())).stream().findFirst().orElse(0L));
            result.put("reviews", db.queryForList("""
                SELECT r.rating,r.comment_text,r.created_at FROM ride_reviews r JOIN ride_orders o ON o.id=r.order_id
                WHERE
                """ + completed + " ORDER BY r.created_at DESC LIMIT 5", user.id()));
        } else {
            result.put("frequent",
                db.queryForList(
                    """
                        SELECT destination_name AS address,COUNT(*) AS trips FROM ride_orders o
                        WHERE
                        """ + completed + " "
                        + """
                            AND NOT EXISTS (SELECT 1 FROM ride_places p WHERE p.owner_id=o.passenger_id AND p.address=o.destination_name)
                            GROUP BY destination_name HAVING COUNT(*)>=3 ORDER BY trips DESC LIMIT 1
                            """,
                    user.id()));
            result.put("costs", db.queryForList("""
                SELECT YEAR(o.created_at) AS yy,MONTH(o.created_at) AS mm,SUM(
                  (SELECT COALESCE(SUM(p.amount),0) FROM money_payments p WHERE p.order_id=o.id AND p.status='SUCCESS')
                 -(SELECT COALESCE(SUM(r.amount),0) FROM money_refunds r WHERE r.order_id=o.id AND r.status='SUCCESS')
                ) AS cost FROM ride_orders o WHERE
                """ + completed + " GROUP BY YEAR(o.created_at),MONTH(o.created_at) ORDER BY yy DESC,mm DESC LIMIT 12",
                user.id()));
            result.put("spent", db.queryForObject("""
                SELECT COALESCE(SUM(
                  (SELECT COALESCE(SUM(p.amount),0) FROM money_payments p WHERE p.order_id=o.id AND p.status='SUCCESS')
                 -(SELECT COALESCE(SUM(r.amount),0) FROM money_refunds r WHERE r.order_id=o.id AND r.status='SUCCESS')
                ),0) FROM ride_orders o WHERE
                """ + completed, java.math.BigDecimal.class, user.id()));
        }
        return result;
    }
}
