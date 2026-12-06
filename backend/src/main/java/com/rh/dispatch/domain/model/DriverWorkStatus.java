package com.rh.dispatch.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * 司机工作状态快照（t_driver_work_status）。
 *
 * @param version 乐观锁版本：PUT 动作必须带 expectedVersion，避免多端并发覆盖
 */
public record DriverWorkStatus(
        String driverId,
        WorkStatus workStatus,
        Instant onlineSince,
        String currentOrderId,
        List<String> operatingCityCodes,
        Double lastLng,
        Double lastLat,
        Instant lastFixAt,
        long version,
        Instant updatedAt) {

    public boolean hasOperatingCity() {
        return operatingCityCodes != null && !operatingCityCodes.isEmpty();
    }
}
