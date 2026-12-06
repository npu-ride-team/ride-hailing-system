package com.rh.dispatch.domain.model;

import java.time.Instant;

/**
 * 派单任务（t_dispatch_task 的一行）。
 *
 * <p>同一订单在同一时刻只允许一条 {@link TaskStatus#active()} 的任务：
 * 由 {@code UNIQUE(order_id, active_flag)} 兜底，不依赖应用层自觉。</p>
 */
public record DispatchTask(
        long id,
        String attemptId,
        String orderId,
        int round,
        String driverId,
        String passengerId,
        String cityCode,
        TaskStatus status,
        double pickupLng,
        double pickupLat,
        String pickupAddress,
        Double destLng,
        Double destLat,
        String destAddress,
        Integer distanceMeters,
        Integer durationSeconds,
        Long estimatedAmountFen,
        Instant expiresAt,
        Instant pushedAt,
        Instant respondedAt,
        String rejectReason,
        long version,
        Instant createdAt) {

    public long secondsUntilExpire(Instant now) {
        if (expiresAt == null) {
            return 0L;
        }
        return Math.max(0L, expiresAt.getEpochSecond() - now.getEpochSecond());
    }
}
