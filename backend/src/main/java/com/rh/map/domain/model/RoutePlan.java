package com.rh.map.domain.model;

import java.util.List;

/**
 * 路线规划结果。
 *
 * <p>
 * {@code distanceMeters}/{@code durationSeconds} 必须是高德原值，<b>不得为 0</b>： 地图失败要用 503 显式失败，不能用 0 距离继续下单（IF-04）。
 * </p>
 */
public record RoutePlan(int distanceMeters, int durationSeconds, List<GeoPoint> polyline, String provider) {
}
