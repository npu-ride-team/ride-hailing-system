package com.rh.dispatch.domain.model;

import java.time.Instant;

/** 单条位置点（t_driver_location）。 */
public record LocationFix(
        String driverId,
        String orderId,
        String cityCode,
        double lng,
        double lat,
        Integer accuracyM,
        Instant collectedAt,
        long seq) {
    public static final int MAX_ACCURACY_METERS = 200;

    /** 兼容没有精度字段的旧端；显式上报的精度必须有效。 */
    public static boolean usable(Integer accuracy) {
        return accuracy == null || (accuracy >= 0 && accuracy <= MAX_ACCURACY_METERS);
    }
}
