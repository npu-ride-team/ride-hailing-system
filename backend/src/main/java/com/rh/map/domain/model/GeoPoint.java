package com.rh.map.domain.model;

import java.util.Locale;

import com.rh.common.geo.GeoMath;

/**
 * 地理坐标（GCJ-02，经度在前）。
 *
 * <p>
 * 内部用 double 计算；对外输出统一 6 位小数<b>字符串</b>，避免前端浮点精度与 "经度在前"顺序被误解（service-catalog §4.4）。
 * </p>
 */
public record GeoPoint(double lng, double lat) {

    public String lngText() {
        return GeoMath.coord(lng);
    }

    public String latText() {
        return GeoMath.coord(lat);
    }

    /** 高德要求的 {@code lng,lat} 形式（6 位小数）。 */
    public String toAmap() {
        return String.format(Locale.ROOT, "%.6f,%.6f", lng, lat);
    }

    public static GeoPoint parse(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty() || "[]".equals(trimmed)) {
            return null;
        }
        String[] parts = trimmed.split(",");
        if (parts.length != 2) {
            return null;
        }
        try {
            double lng = Double.parseDouble(parts[0]);
            double lat = Double.parseDouble(parts[1]);
            if (!GeoMath.isValidLngLat(lng, lat)) {
                return null;
            }
            return new GeoPoint(GeoMath.round6(lng), GeoMath.round6(lat));
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
