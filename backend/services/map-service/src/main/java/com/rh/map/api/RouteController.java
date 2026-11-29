package com.rh.map.api;

import com.rh.common.api.ApiResponse;
import com.rh.map.api.dto.MapDtos;
import com.rh.map.domain.service.RouteService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 路线规划（{@code [补充]} 端点）。
 *
 * <ul>
 *   <li>{@code GET /api/route}：按起终点规划，返回 {@code routeId} 与抽稀后的 polyline；</li>
 *   <li>{@code GET /api/route/{routeId}}：复用已有路线，供报价与订单引用同一条路线。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/route")
public class RouteController {

    private final RouteService routeService;

    public RouteController(RouteService routeService) {
        this.routeService = routeService;
    }

    @GetMapping
    public ApiResponse<MapDtos.RouteResponse> route(
            @RequestParam double originLng,
            @RequestParam double originLat,
            @RequestParam double destLng,
            @RequestParam double destLat,
            @RequestParam(required = false) String strategy) {

        return ApiResponse.ok(MapDtos.RouteResponse.from(
                routeService.plan(originLng, originLat, destLng, destLat, strategy)));
    }

    @GetMapping("/{routeId}")
    public ApiResponse<MapDtos.RouteResponse> routeById(@PathVariable String routeId) {
        return ApiResponse.ok(MapDtos.RouteResponse.from(routeService.byId(routeId)));
    }
}
