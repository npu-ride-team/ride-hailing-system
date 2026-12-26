package cn.npu.ride;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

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

import com.fasterxml.jackson.databind.JsonNode;

import static cn.npu.ride.ApiError.require;

@RestController
@RequestMapping("/api/personal")
public class PersonalCenter {
    private static final Set<String> WISHES = Set.of("安静乘车", "希望开空调", "行李较多", "需要后备箱");

    private final JdbcTemplate db;
    private final AuthService auth;
    private final Clock clock;

    public PersonalCenter(JdbcTemplate db, AuthService auth, Clock clock) {
        this.db = db;
        this.auth = auth;
        this.clock = clock;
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
    public Object save(@RequestHeader("Authorization") String token, @RequestBody JsonNode body) {
        var user = auth.user(token);
        boolean rider = "PASSENGER".equals(user.role());
        require(!"ADMIN".equals(user.role()), 403, "管理员请使用联系方式设置");
        boolean legacy = !body.has("section");
        String section = body.path("section").textValue();
        boolean basic = legacy || "BASIC".equals(section);
        boolean preferences = legacy || "PREFERENCES".equals(section);
        require(body.isObject() && (basic || preferences), 400, "请选择要保存的资料或偏好");

        // Parse only the selected form. An omitted field must be distinguishable from an explicit reset.
        var changes = new LinkedHashMap<String, Object>();
        if (basic) {
            basicChanges(body, legacy, changes);
        }
        if (preferences) {
            preferenceChanges(body, legacy, rider, changes);
        }
        boolean nickname = basic && body.hasNonNull("nickname");
        require(nickname || !changes.isEmpty(), 400, "请填写要保存的内容");
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, user.id());
        if (changes.get("home_city") instanceof String city && !city.isEmpty()) {
            require(!db.queryForList("SELECT code FROM fare_cities WHERE code=? AND enabled=TRUE", city).isEmpty(), 400,
                "请选择已开通的城市");
        }
        if (nickname) {
            String name = text(body, "nickname");
            if (!name.equals(user.nickname())) {
                auth.updateNickname(user, name);
            }
        }
        if (!changes.isEmpty()) {
            db.update("INSERT INTO ride_personal(user_id) VALUES (?) ON DUPLICATE KEY UPDATE user_id=user_id",
                user.id());
            // Column names are fixed by the two parsers below. All user values are bound parameters.
            String assignments = String.join("=?,", changes.keySet()) + "=?";
            var args = new ArrayList<>(changes.values());
            args.add(user.id());
            db.update("UPDATE ride_personal SET " + assignments + " WHERE user_id=?", args.toArray());
        }
        return Map.of("saved", true);
    }

    private static String text(JsonNode body, String key) {
        require(body.path(key).isTextual(), 400, "请检查资料或偏好的填写格式");
        return body.get(key).textValue();
    }

    private void basicChanges(JsonNode body, boolean legacy, Map<String, Object> changes) {
        if (legacy || body.has("gender")) {
            String gender = text(body, "gender");
            require(Set.of("", "男", "女", "不公开").contains(gender), 400, "请选择有效的性别选项");
            changes.put("gender", gender);
        }
        if (legacy || body.has("birthday")) {
            LocalDate date = null;
            if (body.hasNonNull("birthday") && !(legacy && "".equals(body.get("birthday").textValue()))) {
                try {
                    date = LocalDate.parse(text(body, "birthday"));
                } catch (DateTimeParseException ex) {
                    throw new ApiError.Failure(400, "请填写有效的出生日期");
                }
                require(!date.isAfter(LocalDate.now(clock.withZone(ZoneId.of("Asia/Shanghai")))), 400, "出生日期不能晚于今天");
            }
            changes.put("birthday", date);
        }
        if (legacy || body.has("homeCity")) {
            String city = text(body, "homeCity");
            require(city.length() <= 20, 400, "请选择已开通的城市");
            changes.put("home_city", city);
        }
        if (legacy || body.has("signature")) {
            String signature = text(body, "signature");
            require(signature.length() <= 50, 400, "签名最多50个字符");
            require(signature.codePoints().noneMatch(Character::isISOControl), 400, "签名不能包含控制字符");
            changes.put("signature", signature.strip());
        }
    }

    private static void preferenceChanges(JsonNode body, boolean legacy, boolean rider, Map<String, Object> changes) {
        if (legacy || body.has("carType")) {
            String type = text(body, "carType");
            require(type.isEmpty() || rider && Set.of("ECONOMY", "STANDARD", "PREMIUM").contains(type), 400,
                "请选择有效的乘客车型偏好");
            changes.put("car_type", type);
        }
        if (legacy || body.has("wishes")) {
            JsonNode wishes = body.path("wishes");
            require(wishes.isArray() && wishes.size() <= WISHES.size() && (rider || wishes.isEmpty()), 400, "请检查乘车需求");
            var selected = new LinkedHashSet<String>();
            for (var item : wishes) {
                require(item.isTextual() && WISHES.contains(item.textValue()), 400, "请选择有效的乘车需求");
                selected.add(item.textValue());
            }
            changes.put("wishes", String.join("、", selected));
        }
        for (var key : Set.of("voiceAlert", "soundAlert")) {
            if (legacy || body.has(key)) {
                require(!body.has(key) || body.get(key).isBoolean(), 400, "请检查接单提醒设置");
                boolean enabled = body.path(key).asBoolean(false);
                require(!rider || !enabled, 400, "偏好与账号身份不符");
                changes.put("voiceAlert".equals(key) ? "voice_alert" : "sound_alert", enabled);
            }
        }
        if (legacy || body.has("routeMode")) {
            String route = body.hasNonNull("routeMode") ? text(body, "routeMode") : null;
            require(route == null || Set.of("0", "13", "12").contains(route), 400, "请选择有效的路线偏好");
            changes.put("route_mode", route);
        }
        if (legacy || body.has("orderSort")) {
            String sort = body.hasNonNull("orderSort") ? text(body, "orderSort") : null;
            require(sort == null || Set.of("NEAR", "RECENT").contains(sort), 400, "请选择有效的订单排序方式");
            require(legacy || !rider || sort == null || "NEAR".equals(sort), 400, "偏好与账号身份不符");
            changes.put("order_sort", sort);
        }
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
