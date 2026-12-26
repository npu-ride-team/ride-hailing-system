package cn.npu.ride.integration;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.springframework.stereotype.Component;

import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.geo.GeoMath;
import com.rh.map.domain.model.RouteRecord;
import com.rh.map.infra.persistence.RouteCacheRepository;

import cn.npu.ride.ServiceAreas;

import static cn.npu.ride.ApiError.require;

/** 报价和下单共用同一份服务端路线校验，客户端提交的坐标和试算数值不能替代地图结果。 */
@Component
public class BookingRoutes {
    private final ServiceAreas areas;
    private final RouteCacheRepository routes;

    public BookingRoutes(ServiceAreas areas, RouteCacheRepository routes) {
        this.areas = areas;
        this.routes = routes;
    }

    public record Verified(RouteRecord route, BigDecimal km, BigDecimal minutes) {
    }

    public Verified load(String id, String city) {
        RouteRecord route = routes.findById(id).orElseThrow(() -> new BizException(ErrorCode.ROUTE_NOT_FOUND));
        require("AMAP".equals(route.provider()), 409, "请选择高德地图规划的路线");
        var area = areas.one(city);
        require(area.open(), 409, "运营城市不可用，请管理员检查服务范围与价格");
        require(
            GeoMath.distanceMeters(area.lng(), area.lat(), route.originLng(), route.originLat()) <= area.radius()
                && GeoMath.distanceMeters(area.lng(), area.lat(), route.destLng(), route.destLat()) <= area.radius(),
            400, "起终点超出该城市运营范围，请调整运营城市或路线");
        require(route.distanceMeters() >= 100 && route.distanceMeters() <= 200000, 400, "当前支持0.1至200公里");
        require(route.durationSeconds() > 0, 400, "路线时长无效");
        return new Verified(route, BigDecimal.valueOf(route.distanceMeters(), 3).setScale(2, RoundingMode.HALF_UP),
            BigDecimal.valueOf(route.durationSeconds()).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP));
    }
}
