package cn.npu.ride.integration;

import cn.npu.ride.AuthService.User;
import cn.npu.ride.OrderService;
import cn.npu.ride.PricingService;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.geo.GeoMath;
import com.rh.dispatch.domain.service.DispatchEngine;
import com.rh.map.domain.model.RouteRecord;
import com.rh.map.infra.persistence.RouteCacheRepository;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Map;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

@Service
public class BookingService {
    private final JdbcTemplate db;
    private final OrderService orders;
    private final PricingService pricing;
    private final RouteCacheRepository routes;
    private final DispatchEngine engine;
    private final boolean demo;
    private final int cityRadius;

    public BookingService(JdbcTemplate db, OrderService orders, PricingService pricing,
                          RouteCacheRepository routes, DispatchEngine engine,
                          @Value("${rh.integration.demo-enabled:true}") boolean demo,
                          @Value("${rh.order.city-radius-meters:50000}") int cityRadius) {
        this.db=db;
        this.orders=orders;
        this.pricing=pricing;
        this.routes=routes;
        this.engine=engine;
        this.demo=demo;
        this.cityRadius=cityRadius;
    }

    public record Booking(@NotBlank @Size(max=36) String quoteId, @NotBlank String routeId,
                          @NotBlank String carType, @NotBlank @Size(max=120) String originAddress,
                          @NotBlank @Size(max=120) String destAddress) {}
    public record Created(long id, boolean replay) {}

    public RouteRecord demoRoute() {
        require(demo,404,"演示路线未开放");
        return new RouteRecord("demo-xian-01","demo",108.940174,34.341568,108.948,34.334,
                "DEMO",1500,360,"[]","DEMO",Instant.now().plusSeconds(900));
    }

    private RouteRecord route(String id,String city) {
        if ("demo-xian-01".equals(id)) {
            require("XIAN".equals(city),400,"演示路线仅支持西安");
            return demoRoute();
        }
        RouteRecord r=routes.findById(id).orElseThrow(() -> new BizException(ErrorCode.ROUTE_NOT_FOUND));
        var names=db.queryForList("SELECT name FROM fare_cities WHERE code=? AND enabled=TRUE",String.class,city);
        require(!names.isEmpty(),409,"运营城市不可用");
        double[] center=UnifiedDispatchController.centerOf(city,names.get(0));
        require(center!=null && GeoMath.distanceMeters(center[0],center[1],r.originLng(),r.originLat())<=cityRadius
                && GeoMath.distanceMeters(center[0],center[1],r.destLng(),r.destLat())<=cityRadius,
                400,"起终点超出该城市联调范围，请调整运营城市或路线");
        return r;
    }

    private BigDecimal km(RouteRecord r) {
        require(r.distanceMeters()>=100 && r.distanceMeters()<=200000,400,"当前支持0.1至200公里");
        return BigDecimal.valueOf(r.distanceMeters(),3).setScale(2,RoundingMode.HALF_UP);
    }

    private BigDecimal minutes(RouteRecord r) {
        require(r.durationSeconds()>0,400,"路线时长无效");
        return BigDecimal.valueOf(r.durationSeconds()).divide(BigDecimal.valueOf(60),2,RoundingMode.HALF_UP);
    }

    public Map<String,Object> quote(User user,String routeId,String city,String type) {
        role(user,"PASSENGER");
        var r=route(routeId,city);
        require("ECONOMY".equals(type),400,"当前联调司机仅支持经济型");
        var q=(Map<?,?>) pricing.quote(user.id(),city,type,routeId,km(r),minutes(r));
        return Map.of("quoteId",q.get("id"),"amountFen",((BigDecimal)q.get("amount")).movePointRight(2).longValueExact(),
                "expiresAt",q.get("expires_at"),"routeId",routeId);
    }

    @Transactional
    public Created create(User user,String key,Booking b) {
        role(user,"PASSENGER");
        require(key!=null && !key.isBlank() && key.length()<=80,400,"请提供有效的 Idempotency-Key");
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE",Long.class,user.id());
        var rows=db.queryForList("""
                SELECT q.*,r.city_code,r.vehicle_type FROM fare_quotes q JOIN fare_rules r ON r.id=q.rule_id
                WHERE q.id=? AND q.owner_id=?
                """,b.quoteId(),user.id());
        require(!rows.isEmpty(),404,"未找到本人的报价");
        var q=rows.get(0);
        require(q.get("route_id").equals(b.routeId()) && q.get("vehicle_type").equals(b.carType())
                && "ECONOMY".equals(b.carType()),409,"报价与路线或车型不一致");
        var prior=db.queryForList("""
                SELECT o.*,b.quote_id FROM ride_booking b JOIN ride_orders o ON o.id=b.order_id
                WHERE b.passenger_id=? AND (b.request_key=? OR b.quote_id=?)
                """,user.id(),key,b.quoteId());
        if (!prior.isEmpty()) {
            var old=prior.get(0);
            require(prior.size()==1 && old.get("quote_id").equals(b.quoteId())
                    && old.get("origin_name").equals(b.originAddress())
                    && old.get("destination_name").equals(b.destAddress()),409,"重复建单参数不一致");
            return new Created(((Number)old.get("id")).longValue(),true);
        }
        require(db.queryForList("SELECT order_id FROM fare_order_quotes WHERE quote_id=?",b.quoteId()).isEmpty(),
                409,"报价已被其他订单使用");
        var r=route(b.routeId(),q.get("city_code").toString());
        require(km(r).equals(q.get("distance_km")) && minutes(r).equals(q.get("duration_minutes")),
                409,"报价里程或时长与路线不一致");
        var created=orders.createQuoted(user,b.quoteId(),b.originAddress(),b.destAddress());
        long id=((Number)created.get("id")).longValue();
        db.update("""
                UPDATE ride_orders SET origin_lng=?,origin_lat=?,dest_lng=?,dest_lat=?,version=1 WHERE id=?
                """,r.originLng(),r.originLat(),r.destLng(),r.destLat(),id);
        db.update("""
                INSERT INTO ride_booking(order_id,passenger_id,request_key,quote_id,distance_meters,duration_seconds)
                VALUES (?,?,?,?,?,?)
                """,id,user.id(),key,b.quoteId(),r.distanceMeters(),r.durationSeconds());
        return new Created(id,false);
    }

    // 单独事务，未匹配到司机仍保留原单；与取消共用同一把订单行锁。
    @Transactional
    public void dispatch(User user,long id) {
        role(user,"PASSENGER");
        orders.locked(id);
        var o=orders.detail(user,id);
        require("WAITING".equals(o.get("status")),409,"仅待接订单可派单");
        var rows=db.queryForList("""
                SELECT b.*,r.city_code FROM ride_booking b JOIN fare_quotes q ON q.id=b.quote_id
                JOIN fare_rules r ON r.id=q.rule_id WHERE b.order_id=?
                """,id);
        require(!rows.isEmpty(),409,"订单缺少路线快照");
        var b=rows.get(0);
        engine.createTask(new DispatchEngine.CreateCommand(Long.toString(id),((Number)o.get("version")).longValue(),
                b.get("city_code").toString(),Long.toString(user.id()),
                ((Number)o.get("origin_lng")).doubleValue(),((Number)o.get("origin_lat")).doubleValue(),
                o.get("origin_name").toString(),((Number)o.get("dest_lng")).doubleValue(),
                ((Number)o.get("dest_lat")).doubleValue(),o.get("destination_name").toString(),
                ((Number)b.get("distance_meters")).intValue(),((Number)b.get("duration_seconds")).intValue(),
                ((BigDecimal)o.get("amount")).movePointRight(2).longValueExact(),null,null));
    }
}
