package com.rh.dispatch.domain.port;

import java.util.Optional;

/**
 * 司机资格与车辆（IF-02）。提供方：B 的 user-service。
 */
public interface DriverQualificationPort {

    Optional<QualificationView> get(String driverId);
}
