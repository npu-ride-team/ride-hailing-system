package com.rh.dispatch.api;

import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.dispatch.api.dto.DispatchDtos;
import com.rh.dispatch.api.dto.Requests;
import com.rh.dispatch.domain.service.LocationService;
import com.rh.web3.AuthContext;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/** 位置上报（IF-09 提供方）。 */
@RestController
public class LocationController {

    private final LocationService locationService;
    private final java.util.Optional<TripActivity> tripActivity;

    @FunctionalInterface
    public interface TripActivity {
        void recorded(String authorization, String driverId);
    }

    public LocationController(LocationService locationService, java.util.Optional<TripActivity> tripActivity) {
        this.locationService = locationService;
        this.tripActivity = tripActivity;
    }

    @PostMapping("/api/point/upload")
    public ApiResponse<DispatchDtos.UploadResultView> upload(AuthContext auth,
                                                             @RequestHeader(value="Authorization", required=false) String authorization,
                                                             @Valid @RequestBody Requests.UploadRequest request) {
        if (!auth.isDriver()) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅司机账号可上报位置");
        }

        LocationService.UploadResult result = locationService.upload(auth.userId(),
                new LocationService.UploadCommand(
                        request.orderId(),
                        request.lng(),
                        request.lat(),
                        request.accuracyM(),
                        parseTime(request.collectedAt()),
                        request.seq(),
                        auth.sessionRef(),
                        request.source(),
                        request.reporterId(),
                        Boolean.TRUE.equals(request.takeover())));

        // 只为当前司机、当前会话、服务端确认归属且成功写入的轨迹续期。
        if (result.accepted() && result.onTrip()) {
            tripActivity.ifPresent(activity -> activity.recorded(authorization, auth.userId()));
        }
        return ApiResponse.ok(new DispatchDtos.UploadResultView(
                result.accepted(), result.reason(), result.lastSeq()));
    }

    private Instant parseTime(String text) {
        if (text == null || text.isBlank()) {
            return Instant.now();
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException ex) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "collectedAt",
                    "采集时间需为 RFC3339，如 2026-11-29T10:15:52+08:00");
        }
    }
}
