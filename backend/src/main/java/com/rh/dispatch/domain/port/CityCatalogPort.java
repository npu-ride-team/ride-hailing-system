package com.rh.dispatch.domain.port;

import java.util.Optional;

/**
 * 开城与车型（IF-03）。提供方：D 的 pricing-service。
 *
 * <p>
 * "行政区存在"不等于"平台已开城"：运营城市必须同时满足平台开城与车辆可运营城市。
 * </p>
 */
public interface CityCatalogPort {

    /** 单个城市的开通状态与支持车型；未开通或不存在返回 empty。 */
    Optional<OpenCityView> get(String cityCode);
}
