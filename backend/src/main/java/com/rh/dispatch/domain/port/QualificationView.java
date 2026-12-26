package com.rh.dispatch.domain.port;

import java.util.Set;

/**
 * 司机资格视图（IF-02，由 B 的 user-service 提供）。
 *
 * <p>C 只读，不回写。上线与派单前都必须实时校验，<b>不能只信任一次查询的旧结果</b>。</p>
 */
public record QualificationView(
        String driverId,
        String status,
        boolean disabled,
        String carId,
        String plateNo,
        String carType,
        Set<String> serviceTypes,
        Set<String> operableCityCodes,
        long version) {

    public boolean permitsCity(String code) {
        return operableCityCodes.isEmpty() || operableCityCodes.contains(code);
    }

    public boolean acceptsAny(OpenCityView city) {
        return city.opened() && city.carTypes() != null && city.carTypes().stream().anyMatch(serviceTypes::contains);
    }

    public boolean approved() {
        return "APPROVED".equalsIgnoreCase(status) && !disabled;
    }

    public boolean hasVehicle() {
        return carId != null && !carId.isBlank();
    }
}
