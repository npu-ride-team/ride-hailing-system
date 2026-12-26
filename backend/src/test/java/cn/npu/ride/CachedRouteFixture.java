package cn.npu.ride;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.rh.map.domain.model.RouteRecord;
import com.rh.map.infra.persistence.RouteCacheRepository;

/** 用独立测试库替代地图网络调用，不改变生产环境的供应商、路线缓存或里程校验。 */
abstract class CachedRouteFixture {
    @Autowired
    private RouteCacheRepository routes;
    @Autowired
    private JdbcTemplate fixtureDb;
    @Autowired
    private PricingService fixturePricing;
    @Autowired
    private OrderService fixtureOrders;

    String cacheRoute(double lng, double lat, double destLng, double destLat, int meters, int seconds) {
        String id = UUID.randomUUID().toString();
        return routes.upsertAndGetId(new RouteRecord(id, id, lng, lat, destLng, destLat, "DEFAULT", meters, seconds,
            "[]", "AMAP", Instant.now().plusSeconds(900)));
    }

    String cacheRoute(int meters, int seconds) {
        return cacheRoute(108.940174, 34.341568, 108.948874, 34.351068, meters, seconds);
    }

    /** 先完成正常报价和建单，再在测试库中还原旧库没有坐标、报价绑定和预约记录的历史状态。 */
    long legacyOrder(AuthService.User passenger, String carType, int km) {
        String route = cacheRoute(km * 1000, 600);
        var quote =
            fixturePricing.quote(passenger.id(), "XIAN", carType, route, BigDecimal.valueOf(km), BigDecimal.TEN, null);
        String quoteId = quote.get("id").toString();
        var created = fixtureOrders.createQuoted(passenger, quoteId, "学校", "车站", quoteId);
        long id = ((Number)created.get("id")).longValue();
        fixtureDb.update("DELETE FROM ride_booking WHERE order_id=?", id);
        fixtureDb.update("DELETE FROM fare_order_quotes WHERE order_id=?", id);
        fixtureDb.update("DELETE FROM fare_quotes WHERE id=?", quoteId);
        fixtureDb.update("""
            UPDATE ride_orders SET origin_lng=NULL, origin_lat=NULL, dest_lng=NULL, dest_lat=NULL, version=0 WHERE id=?
            """, id);
        return id;
    }
}
