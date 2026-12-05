package com.rh.map.domain.util;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.map.domain.model.GeoPoint;

import java.util.ArrayList;
import java.util.List;

/**
 * polyline 编解码：统一使用 {@code [[lng,lat],...]} 的 JSON 数组，并做等距抽稀。
 *
 * <p>抽稀是必要的：高德驾车路线动辄几千个点，直接下发会让首屏与 SSE 负载不可控。
 * 只抽稀展示点，<b>不改变</b> {@code distanceMeters}/{@code durationSeconds} 的原始值。</p>
 */
public final class PolylineCodec {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PolylineCodec() {
    }

    public static String encode(List<GeoPoint> points, int maxPoints) {
        List<List<Double>> payload = new ArrayList<>();
        for (GeoPoint point : sample(points, maxPoints)) {
            payload.add(List.of(point.lng(), point.lat()));
        }
        try {
            return MAPPER.writeValueAsString(payload);
        } catch (Exception ex) {
            throw new IllegalStateException("polyline 序列化失败", ex);
        }
    }

    public static List<GeoPoint> decode(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<List<Double>> payload = MAPPER.readValue(json, new TypeReference<>() {
            });
            List<GeoPoint> points = new ArrayList<>(payload.size());
            for (List<Double> pair : payload) {
                if (pair != null && pair.size() >= 2) {
                    points.add(new GeoPoint(pair.get(0), pair.get(1)));
                }
            }
            return points;
        } catch (Exception ex) {
            return List.of();
        }
    }

    public static List<GeoPoint> sample(List<GeoPoint> points, int maxPoints) {
        if (points == null || points.isEmpty()) {
            return List.of();
        }
        if (maxPoints <= 0 || points.size() <= maxPoints) {
            return points;
        }
        int step = (int) Math.ceil(points.size() / (double) maxPoints);
        List<GeoPoint> sampled = new ArrayList<>(maxPoints + 1);
        for (int i = 0; i < points.size(); i += step) {
            sampled.add(points.get(i));
        }
        GeoPoint last = points.get(points.size() - 1);
        if (!sampled.get(sampled.size() - 1).equals(last)) {
            sampled.add(last);
        }
        return sampled;
    }
}
