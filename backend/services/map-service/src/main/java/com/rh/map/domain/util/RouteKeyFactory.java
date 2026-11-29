package com.rh.map.domain.util;

import com.rh.map.domain.model.GeoPoint;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 路线缓存键：同一对起终点 + 同一策略 + 同一坐标系 → 同一个 key。
 *
 * <p>这是 IF-04「地图展示、报价与订单使用同一条路线」的实现基础：只要坐标一致，
 * 不同调用方拿到的一定是同一个 {@code routeId}。</p>
 */
public final class RouteKeyFactory {

    private RouteKeyFactory() {
    }

    public static String key(GeoPoint origin, GeoPoint dest, String strategy) {
        String normalized = origin.lngText() + "," + origin.latText()
                + "->" + dest.lngText() + "," + dest.latText()
                + "|" + (strategy == null || strategy.isBlank() ? "0" : strategy)
                + "|GCJ02";
        return sha256Hex(normalized);
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }
}
