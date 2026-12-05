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
}
