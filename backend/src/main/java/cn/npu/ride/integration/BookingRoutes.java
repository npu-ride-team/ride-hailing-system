package cn.npu.ride.integration;

import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.geo.GeoMath;
import com.rh.map.domain.model.RouteRecord;
import com.rh.map.infra.persistence.RouteCacheRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

import static cn.npu.ride.ApiError.require;

/** 报价和下单共用同一份服务端路线校验，客户端提交的坐标和试算数值不能替代地图结果。 */
@Component
public class BookingRoutes {
    private final JdbcTemplate db;
    private final RouteCacheRepository routes;
    private final int cityRadius;

    public BookingRoutes(JdbcTemplate db, RouteCacheRepository routes,
                         @Value("${rh.order.city-radius-meters:50000}") int cityRadius) {
        this.db = db;
        this.routes = routes;
        this.cityRadius = cityRadius;
    }

    public record Verified(RouteRecord route, BigDecimal km, BigDecimal minutes) {}

    public Verified load(String id, String city) {
        RouteRecord route = routes.findById(id).orElseThrow(() -> new BizException(ErrorCode.ROUTE_NOT_FOUND));
        require("AMAP".equals(route.provider()), 409, "请选择高德地图规划的路线");
        var names = db.queryForList("SELECT name FROM fare_cities WHERE code=? AND enabled=TRUE", String.class, city);
        require(!names.isEmpty(), 409, "运营城市不可用");
        double[] center = UnifiedDispatchController.centerOf(city, names.get(0));
        require(center != null && GeoMath.distanceMeters(center[0], center[1], route.originLng(), route.originLat()) <= cityRadius
                && GeoMath.distanceMeters(center[0], center[1], route.destLng(), route.destLat()) <= cityRadius,
                400, "起终点超出该城市运营范围，请调整运营城市或路线");
        require(route.distanceMeters() >= 100 && route.distanceMeters() <= 200000, 400, "当前支持0.1至200公里");
        require(route.durationSeconds() > 0, 400, "路线时长无效");
        return new Verified(route, BigDecimal.valueOf(route.distanceMeters(), 3).setScale(2, RoundingMode.HALF_UP),
                BigDecimal.valueOf(route.durationSeconds()).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP));
    }
}
