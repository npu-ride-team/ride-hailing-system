package cn.npu.ride;

import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rh.common.api.ApiResponse;
import com.rh.common.id.Ulid;
import com.rh.map.api.dto.MapDtos;
import com.rh.map.domain.model.GeoPoint;
import com.rh.map.domain.model.RouteRecord;
import com.rh.map.domain.service.RouteService;
import com.rh.map.domain.util.PolylineCodec;
import com.rh.map.infra.persistence.RouteCacheRepository;

import cn.npu.ride.integration.BookingRoutes;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

@RestController
@RequestMapping("/api/travel")
public class ViaRoutes {
    private final RouteService routes;
    private final RouteCacheRepository cache;
    private final BookingRoutes booking;
    private final AuthService auth;
    private final JdbcTemplate db;
    private final OrderService orders;

    public ViaRoutes(RouteService routes, RouteCacheRepository cache, BookingRoutes booking, AuthService auth,
        JdbcTemplate db, OrderService orders) {
        this.routes = routes;
        this.cache = cache;
        this.booking = booking;
        this.auth = auth;
        this.db = db;
        this.orders = orders;
    }

    @GetMapping("/via")
    public Object via(@RequestHeader("Authorization") String token, @RequestParam String legs,
        @RequestParam String city) {
        role(auth.user(token), "PASSENGER");
        String[] ids = legs.split(",");
        require(ids.length >= 2 && ids.length <= 4, 400, "最多三个途经点");
        var path = new ArrayList<GeoPoint>();
        int meters = 0, seconds = 0;
        RouteRecord first = null, last = null;
        Instant expires = Instant.MAX;
        for (String id : ids) {
            var r = booking.load(id, city).route();
            require(!"via".equals(r.strategy()), 400, "请逐段规划");
            if (first == null) {
                first = r;
            }
            if (last != null) {
                require(last.destLng() == r.originLng() && last.destLat() == r.originLat(), 400, "途经点不连续");
            }
            meters += r.distanceMeters();
            seconds += r.durationSeconds();
            path.addAll(PolylineCodec.decode(r.polylineJson()));
            if (r.expiresAt().isBefore(expires)) {
                expires = r.expiresAt();
            }
            last = r;
        }
        require(meters <= 200000, 400, "总路线不能超过 200 公里");
        String key = "via-" + UUID.nameUUIDFromBytes(legs.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var record = new RouteRecord(Ulid.newId("rt"), key, first.originLng(), first.originLat(), last.destLng(),
            last.destLat(), "via", meters, seconds, PolylineCodec.encode(path, 1500), "AMAP", expires);
        return ApiResponse.ok(MapDtos.RouteResponse.from(routes.byId(cache.upsertAndGetId(record))));
    }

    @GetMapping("/plan/{id}")
    public Object plan(@RequestHeader("Authorization") String token, @PathVariable long id) {
        orders.detail(auth.user(token), id);
        var ids = db.queryForList(
            "SELECT q.route_id FROM ride_booking b JOIN fare_quotes q ON q.id=b.quote_id WHERE b.order_id=?",
            String.class, id);
        require(!ids.isEmpty(), 404, "无规划路线");
        return ApiResponse.ok(MapDtos.RouteResponse.from(routes.byId(ids.getFirst())));
    }
}
