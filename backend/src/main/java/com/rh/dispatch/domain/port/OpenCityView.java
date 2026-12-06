package com.rh.dispatch.domain.port;

/** 已开通城市（IF-03，由 D 的 pricing-service 提供）。 */
public record OpenCityView(
        String cityCode,
        String name,
        boolean opened,
        String ruleVersion,
        java.util.Set<String> carTypes) {
}
