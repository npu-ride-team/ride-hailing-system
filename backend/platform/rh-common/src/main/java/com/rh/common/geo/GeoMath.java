package com.rh.common.geo;

/**
 * 经纬度计算工具。约定：GCJ-02 坐标系，经度在前（lng, lat），6 位小数。
 *
 * <p>只做"展示与排序用"的近似计算；用于计费/校验的距离必须来自 map-service 的路线结果或
 * 轨迹摘要，不能在这里重算后当作业务事实。</p>
 */
public final class GeoMath {

    /** 地球平均半径（米）。 */
    private static final double EARTH_RADIUS_METERS = 6_371_000d;

    private GeoMath() {
    }

    /** 两点球面距离（米），Haversine 公式。 */
    public static double distanceMeters(double lng1, double lat1, double lng2, double lat2) {
        double radLat1 = Math.toRadians(lat1);
        double radLat2 = Math.toRadians(lat2);
        double deltaLat = radLat2 - radLat1;
        double deltaLng = Math.toRadians(lng2 - lng1);

        double a = Math.sin(deltaLat / 2) * Math.sin(deltaLat / 2)
                + Math.cos(radLat1) * Math.cos(radLat2) * Math.sin(deltaLng / 2) * Math.sin(deltaLng / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_METERS * c;
    }

    public static int distanceMetersRounded(double lng1, double lat1, double lng2, double lat2) {
        return (int) Math.round(distanceMeters(lng1, lat1, lng2, lat2));
    }

    /** 输出 6 位小数的坐标字符串（service-catalog §4.4）。 */
    public static String coord(double value) {
        return String.format(java.util.Locale.ROOT, "%.6f", value);
    }

    public static double round6(double value) {
        return Math.round(value * 1_000_000d) / 1_000_000d;
    }

    /** 经纬度合法性（用于入参校验，缺一不可）。 */
    public static boolean isValidLngLat(Double lng, Double lat) {
        return lng != null && lat != null
                && lng >= -180d && lng <= 180d
                && lat >= -90d && lat <= 90d;
    }

    /** 轨迹抽稀用的等距采样上限保护：超过 {@code maxPoints} 时按步长抽取。 */
    public static int sampleStep(int total, int maxPoints) {
        if (total <= maxPoints || maxPoints <= 0) {
            return 1;
        }
        return (int) Math.ceil(total / (double) maxPoints);
    }
}
