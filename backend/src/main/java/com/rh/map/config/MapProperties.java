package com.rh.map.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 地图服务配置（前缀 {@code rh.map}）。
 *
 * <p>
 * 高德 Key 只允许从环境变量注入（{@code AMAP_WEB_KEY}），禁止写在 yml 默认值里、 禁止返回给前端、禁止写日志。
 * </p>
 */
@ConfigurationProperties(prefix = "rh.map")
public class MapProperties {

    private final Amap amap = new Amap();
    private final Cache cache = new Cache();
    private final Route route = new Route();

    public Amap getAmap() {
        return amap;
    }

    public Cache getCache() {
        return cache;
    }

    public Route getRoute() {
        return route;
    }

    public static class Amap {
        private String key = "";
        private String signPrivateKey = "";
        private String baseUrl = "https://restapi.amap.com";
        private int connectTimeoutMs = 500;
        private int readTimeoutMs = 2000;
        private int routeReadTimeoutMs = 3000;

        public String getKey() {
            return key;
        }

        public void setKey(String key) {
            this.key = key;
        }

        public String getSignPrivateKey() {
            return signPrivateKey;
        }

        public void setSignPrivateKey(String signPrivateKey) {
            this.signPrivateKey = signPrivateKey;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getReadTimeoutMs() {
            return readTimeoutMs;
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
        }

        public int getRouteReadTimeoutMs() {
            return routeReadTimeoutMs;
        }

        public void setRouteReadTimeoutMs(int routeReadTimeoutMs) {
            this.routeReadTimeoutMs = routeReadTimeoutMs;
        }

        public boolean configured() {
            return key != null && !key.isBlank();
        }
    }

    public static class Cache {
        private long districtTtlSeconds = 86_400L;
        private long searchTtlSeconds = 300L;
        private long routeTtlSeconds = 600L;

        public long getDistrictTtlSeconds() {
            return districtTtlSeconds;
        }

        public void setDistrictTtlSeconds(long districtTtlSeconds) {
            this.districtTtlSeconds = districtTtlSeconds;
        }

        public long getSearchTtlSeconds() {
            return searchTtlSeconds;
        }

        public void setSearchTtlSeconds(long searchTtlSeconds) {
            this.searchTtlSeconds = searchTtlSeconds;
        }

        public long getRouteTtlSeconds() {
            return routeTtlSeconds;
        }

        public void setRouteTtlSeconds(long routeTtlSeconds) {
            this.routeTtlSeconds = routeTtlSeconds;
        }
    }

    public static class Route {
        private long dbTtlSeconds = 604_800L;
        private int maxPolylinePoints = 200;

        public long getDbTtlSeconds() {
            return dbTtlSeconds;
        }

        public void setDbTtlSeconds(long dbTtlSeconds) {
            this.dbTtlSeconds = dbTtlSeconds;
        }

        public int getMaxPolylinePoints() {
            return maxPolylinePoints;
        }

        public void setMaxPolylinePoints(int maxPolylinePoints) {
            this.maxPolylinePoints = maxPolylinePoints;
        }
    }
}
