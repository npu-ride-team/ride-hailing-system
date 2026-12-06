package com.rh.map.domain.model;

import java.time.Instant;

/** 路线缓存记录（t_route_cache 的一行）。 */
public record RouteRecord(
        String routeId,
        String routeKey,
        double originLng,
        double originLat,
        double destLng,
        double destLat,
        String strategy,
        int distanceMeters,
        int durationSeconds,
        String polylineJson,
        String provider,
        Instant expiresAt) {
}
