package com.rh.map.domain.port;

import java.util.List;

import com.rh.map.domain.model.District;
import com.rh.map.domain.model.GeoPoint;
import com.rh.map.domain.model.Place;
import com.rh.map.domain.model.RoutePlan;

/**
 * 地理能力提供方（当前实现：高德；测试/离线可用 MockGeoProvider）。
 *
 * <p>
 * 所有方法在失败时抛 {@code BizException(MAP_UNAVAILABLE | ROUTE_UNAVAILABLE)}， <b>不返回空结果冒充成功</b>。
 * </p>
 */
public interface GeoProviderPort {

    /**
     * 行政区/城市列表。
     *
     * @param cityCode 指定 adcode 时返回该城市及其下级
     * @param keyword 关键字，可为空
     * @param level 过滤层级：province / city / district，空表示不过滤
     */
    List<District> districts(String cityCode, String keyword, String level);

    /** 地址搜索（POI 模糊提示）。 */
    List<Place> search(String keyword, String cityCode, GeoPoint near, int limit);

    /** 驾车路线规划。 */
    RoutePlan route(GeoPoint origin, GeoPoint dest, String strategy);

    /** 提供方名称，写进缓存用于排障：AMAP / MOCK。 */
    String providerName();
}
