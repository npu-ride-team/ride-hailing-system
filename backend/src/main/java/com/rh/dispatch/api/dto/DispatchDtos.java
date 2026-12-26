package com.rh.dispatch.api.dto;

import com.rh.common.geo.GeoMath;
import com.rh.common.time.Times;
import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.model.DriverWorkStatus;

import java.time.Instant;
import java.util.List;

/**
 * 对外传输对象。坐标一律 6 位小数字符串，时间一律 RFC3339（+08:00）。
 */
public final class DispatchDtos {

    private DispatchDtos() {
    }

    public record WorkStatusView(
            String workStatus,
            List<String> operatingCityCodes,
            long onlineSecondsToday,
            String currentOrderId,
            long version,
            String onlineSince,
            String updatedAt,
            String lastCloseReason) {

        public static WorkStatusView from(DriverWorkStatus status, long onlineSecondsToday, String lastCloseReason) {
            return new WorkStatusView(
                    status.workStatus().name(),
                    status.operatingCityCodes() == null ? List.of() : status.operatingCityCodes(),
                    onlineSecondsToday,
                    status.currentOrderId(),
                    status.version(),
                    Times.rfc3339(status.onlineSince()),
                    Times.rfc3339(status.updatedAt()), lastCloseReason);
        }
    }

    public record PointView(String lng, String lat, String address) {
    }

    public record TaskView(
            String attemptId,
            String orderId,
            int round,
            String status,
            String expiresAt,
            long expiresInSeconds,
            PointView origin,
            PointView dest,
            Integer distanceMeters,
            Integer durationSeconds,
            Long estimatedAmountFen,
            String serviceType,
            long version) {

        public static TaskView from(DispatchTask task, String serviceType) {
            long expiresIn = Math.max(0L, task.expiresAt().getEpochSecond() - Instant.now().getEpochSecond());
            return new TaskView(
                    task.attemptId(),
                    task.orderId(),
                    task.round(),
                    task.status().name(),
                    Times.rfc3339(task.expiresAt()),
                    expiresIn,
                    new PointView(GeoMath.coord(task.pickupLng()), GeoMath.coord(task.pickupLat()),
                            task.pickupAddress()),
                    task.destLng() == null ? null
                            : new PointView(GeoMath.coord(task.destLng()), GeoMath.coord(task.destLat()),
                            task.destAddress()),
                    task.distanceMeters(),
                    task.durationSeconds(),
                    task.estimatedAmountFen(),
                    serviceType,
                    task.version());
        }
    }

    public record UploadResultView(boolean accepted, String reason, long lastSeq) {
    }

    public record TrackPointView(String lng, String lat, String collectedAt) {
    }

    public record TrackView(String orderId, List<TrackPointView> points, int distanceMeters,
                            int durationSeconds, boolean sampled, int totalPoints) {
    }

    public record MeasurementView(boolean available, Integer distanceMeters, Integer durationSeconds,
                                  PointView startPoint, PointView endPoint, PointView lastPoint,
                                  int pointCount, String measurementRef) {
    }
}
