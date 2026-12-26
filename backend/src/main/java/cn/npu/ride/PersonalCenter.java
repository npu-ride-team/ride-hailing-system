package cn.npu.ride;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static cn.npu.ride.ApiError.require;

@RestController
@RequestMapping("/api/personal")
public class PersonalCenter {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final Clock clock;
    public PersonalCenter(JdbcTemplate db, AuthService auth, Clock clock) {
        this.db=db;
        this.auth=auth;
        this.clock=clock;
    }

    public record Settings(@NotNull @Pattern(regexp="|男|女|不公开") String gender,
                           @PastOrPresent LocalDate birthday, @NotNull @Size(max=20) String homeCity,
                           @NotNull @Size(max=50) String signature,
                           @NotNull @Pattern(regexp="|ECONOMY|STANDARD|PREMIUM") String carType,
                           @NotNull @Size(max=4) List<@NotNull @Pattern(regexp="安静乘车|希望开空调|行李较多|需要后备箱") String> wishes,
                           boolean voiceAlert, boolean soundAlert, @Pattern(regexp="0|13|12") String routeMode,
                           @Pattern(regexp="NEAR|RECENT") String orderSort) {}

    @GetMapping
    public Object details(@RequestHeader("Authorization") String token) {
        var user=auth.user(token);
        var result=new LinkedHashMap<String,Object>();
        result.put("profile",db.queryForMap("""
                SELECT i.registered_at,i.email,p.gender,p.birthday,p.home_city,p.signature,p.car_type,p.wishes,p.voice_alert,
                       p.sound_alert,p.route_mode,p.order_sort
                FROM ride_users u LEFT JOIN ride_identity i ON u.id=i.user_id
                LEFT JOIN ride_personal p ON u.id=p.user_id WHERE u.id=?
                """,user.id()));
        result.put("cities",db.queryForList("SELECT code,name FROM fare_cities WHERE enabled=TRUE ORDER BY name"));
        if ("DRIVER".equals(user.role())) result.put("driver",db.queryForMap("""
                SELECT CASE WHEN a.state='APPROVED' THEN a.real_name END AS display_name,
                       a.identity_expiry,a.licence_expiry,a.registration_expiry,
                       e.plate_no,e.vehicle_type,v.brand,v.model,v.color,c.name AS city
                FROM ride_users u LEFT JOIN driver_applications a ON u.id=a.driver_id
                LEFT JOIN driver_eligibility e ON u.id=e.driver_id
                LEFT JOIN ride_vehicles v ON e.plate_no=v.plate_no AND v.archived=FALSE
                LEFT JOIN fare_cities c ON c.code=v.city_code WHERE u.id=?
                """,user.id()));
        return result;
    }

    @PutMapping
    @Transactional
    public Object save(@RequestHeader("Authorization") String token,@Valid @RequestBody Settings s) {
        var user=auth.user(token);
        boolean rider="PASSENGER".equals(user.role());
        require(!"ADMIN".equals(user.role()),403,"管理员请使用联系方式设置");
        require(rider ? !s.voiceAlert() && !s.soundAlert() : s.wishes().isEmpty() && s.carType().isEmpty(),400,"偏好与账号身份不符");
        require(s.signature().codePoints().noneMatch(Character::isISOControl),400,"签名不能包含控制字符");
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE",Long.class,user.id());
        require(s.homeCity().isEmpty() || !db.queryForList("SELECT code FROM fare_cities WHERE code=? AND enabled=TRUE",s.homeCity()).isEmpty(),400,"请选择已开通的城市");
        db.update("DELETE FROM ride_personal WHERE user_id=?",user.id());
        db.update("""
                INSERT INTO ride_personal(user_id,gender,birthday,home_city,signature,car_type,wishes,voice_alert,sound_alert,route_mode,order_sort)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """,user.id(),s.gender(),s.birthday(),s.homeCity(),s.signature().strip(),s.carType(),
                String.join("、",new LinkedHashSet<>(s.wishes())),s.voiceAlert(),s.soundAlert(),s.routeMode(),s.orderSort());
        return Map.of("saved",true);
    }

    @GetMapping("/orders/{id}/wishes")
    public Object wishes(@RequestHeader("Authorization") String token,@PathVariable long id) {
        var user=auth.user(token);
        AuthService.role(user,"DRIVER");
        var rows=db.queryForList("""
                SELECT COALESCE(w.wishes,'') FROM ride_orders o LEFT JOIN ride_order_wishes w ON w.order_id=o.id
                WHERE o.id=? AND o.driver_id=? AND o.status IN ('ACCEPTED','PICKING_UP','ARRIVED','IN_PROGRESS')
                """,String.class,id,user.id());
        require(!rows.isEmpty(),404,"找不到进行中的行程");
        var routes=db.queryForList("""
                SELECT c.strategy FROM ride_booking b JOIN fare_quotes q ON q.id=b.quote_id
                JOIN t_route_cache c ON c.route_id=q.route_id WHERE b.order_id=?
                """,String.class,id);
        return Map.of("wishes",rows.getFirst(),"strategy",routes.isEmpty()?"0":Objects.toString(routes.getFirst(),"0"));
    }

    @GetMapping("/stats")
    public Object stats(@RequestHeader("Authorization") String token) {
        var user=auth.user(token);
        boolean driver="DRIVER".equals(user.role());
        require(driver || "PASSENGER".equals(user.role()),403,"仅供本人查询行程");
        String owner=driver ? "o.driver_id=?" : "o.passenger_id=?";
        String completed=owner+" AND o.status IN ('FINISHED','PAYMENT_REQUESTED','PAID')";
        var result=new LinkedHashMap<String,Object>();
        result.put("totals",db.queryForMap("""
                SELECT COUNT(*) AS trips,COUNT(b.distance_km) AS measured,
                       SUM(b.distance_km) AS km,MAX(b.distance_km) AS longest,SUM(b.duration_minutes) AS minutes,
                       AVG(r.rating) AS rating,COUNT(r.rating) AS ratings
                FROM ride_orders o LEFT JOIN fare_bills b ON b.order_id=o.id
                LEFT JOIN ride_reviews r ON r.order_id=o.id WHERE """+" "+completed,user.id()));
        result.put("cities",db.queryForList("""
                SELECT o.city,COALESCE(c.name,o.city) AS city_name,a.lng,a.lat,COUNT(*) AS trips
                FROM ride_orders o LEFT JOIN fare_cities c ON c.code=o.city
                LEFT JOIN fare_areas a ON a.city_code=o.city WHERE
                """+completed+" GROUP BY o.city,c.name,a.lng,a.lat ORDER BY trips DESC,o.city",user.id()));
        var first=YearMonth.now(clock.withZone(ZoneId.of("Asia/Shanghai"))).minusMonths(5);
        result.put("firstMonth",first.toString());
        result.put("trend",db.queryForList("""
                SELECT YEAR(o.created_at) AS yy,MONTH(o.created_at) AS mm,COUNT(*) AS trips FROM ride_orders o WHERE
                """+completed+" AND o.created_at>=? GROUP BY YEAR(o.created_at),MONTH(o.created_at)",user.id(),first.atDay(1).atStartOfDay()));
        if(driver) {
            result.put("assigned",db.queryForObject("SELECT COUNT(*) FROM ride_orders o WHERE "+owner,Long.class,user.id()));
            result.put("seconds",db.queryForObject("SELECT COALESCE(SUM(duration_seconds),0) FROM t_driver_online_duration WHERE driver_id=? AND ended_at IS NOT NULL",Long.class,Long.toString(user.id())));
            result.put("reviews",db.queryForList("""
                    SELECT r.rating,r.comment_text,r.created_at FROM ride_reviews r JOIN ride_orders o ON o.id=r.order_id
                    WHERE o.driver_id=? ORDER BY r.created_at DESC LIMIT 5
                    """,user.id()));
        } else {
            result.put("frequent",db.queryForList("""
                    SELECT destination_name AS address,COUNT(*) AS trips FROM ride_orders o
                    WHERE o.passenger_id=? AND o.status IN ('FINISHED','PAYMENT_REQUESTED','PAID')
                    AND NOT EXISTS (SELECT 1 FROM ride_places p WHERE p.owner_id=o.passenger_id AND p.address=o.destination_name)
                    GROUP BY destination_name HAVING COUNT(*)>=3 ORDER BY trips DESC LIMIT 1
                    """,user.id()));
            result.put("spent",db.queryForObject("""
                    SELECT COALESCE(SUM(
                      (SELECT COALESCE(SUM(p.amount),0) FROM money_payments p WHERE p.order_id=o.id AND p.status='SUCCESS')
                     -(SELECT COALESCE(SUM(r.amount),0) FROM money_refunds r WHERE r.order_id=o.id AND r.status='SUCCESS')
                    ),0) FROM ride_orders o WHERE
                    """+completed,java.math.BigDecimal.class,user.id()));
        }
        return result;
    }
}
