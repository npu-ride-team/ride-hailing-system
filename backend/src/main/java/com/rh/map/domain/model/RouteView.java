package com.rh.map.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * 对外的路线视图。
 *
 * @param cached 命中缓存（Redis 或 DB）时为 true，便于前端与排障区分"是否真的调了高德"
 */
public record RouteView(
        String routeId,
        int distanceMeters,
        int durationSeconds,
        List<GeoPoint> polyline,
        boolean cached,
        String provider,
        Instant expiresAt) {
}
