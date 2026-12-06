package com.rh.dispatch.api;

import com.rh.common.api.ApiResponse;
import com.rh.dispatch.api.dto.DispatchDtos;
import com.rh.dispatch.domain.service.TrackService;
import com.rh.web3.AuthContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * 行程轨迹（{@code [补充]} 端点）。越权访问返回 403 {@code SUBSCRIBE_FORBIDDEN}。
 */
@RestController
public class TrackController {

    private final TrackService trackService;

    public TrackController(TrackService trackService) {
        this.trackService = trackService;
    }

    @GetMapping("/api/point/track/{orderId}")
    public ApiResponse<DispatchDtos.TrackView> track(AuthContext auth, @PathVariable String orderId) {
        TrackService.TrackView view = trackService.track(auth, orderId);
        return ApiResponse.ok(new DispatchDtos.TrackView(
                view.orderId(),
                view.points().stream()
                        .map(point -> new DispatchDtos.TrackPointView(point.lng(), point.lat(), point.collectedAt()))
                        .toList(),
                view.distanceMeters(),
                view.durationSeconds(),
                view.sampled(),
                view.totalPoints()));
    }
}
