package com.rh.dispatch.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.util.List;

/** 请求体。校验只做"格式/必填"，业务规则校验在 service 层（便于单测与复用）。 */
public final class Requests {

    private Requests() {
    }

    public record WorkStatusRequest(
            @NotBlank(message = "workStatus 不能为空") String workStatus,
            Long expectedVersion) {
    }

    public record CitySettingRequest(
            @NotEmpty(message = "请至少选择一个运营城市") List<String> cityCodes,
            Long expectedVersion) {
    }

    public record UploadRequest(
            String orderId,
            @NotNull(message = "lng 不能为空") Double lng,
            @NotNull(message = "lat 不能为空") Double lat,
            Integer accuracyM,
            String collectedAt,
            @NotNull(message = "seq 不能为空") Long seq,
            @Pattern(regexp = "DEVICE|SIMULATION", message = "定位来源无效") String source,
            @Pattern(regexp = "[A-Za-z0-9_-]{1,64}", message = "定位窗口标识无效") String reporterId,
            Boolean takeover) {
        public UploadRequest(String orderId, Double lng, Double lat, Integer accuracyM, String collectedAt, Long seq) {
            this(orderId, lng, lat, accuracyM, collectedAt, seq, null, null, null);
        }
    }

    public record RejectRequest(String reasonCode) {
    }

    public record CreateTaskRequest(
            @NotBlank(message = "orderId 不能为空") String orderId,
            Long bizVersion,
            @NotBlank(message = "cityCode 不能为空") String cityCode,
            @NotBlank(message = "passengerId 不能为空") String passengerId,
            @NotNull(message = "pickupLng 不能为空") Double pickupLng,
            @NotNull(message = "pickupLat 不能为空") Double pickupLat,
            String pickupAddress,
            Double destLng,
            Double destLat,
            String destAddress,
            Integer distanceMeters,
            Integer durationSeconds,
            Long estimatedAmountFen,
            Integer ttlSeconds) {
    }
}
