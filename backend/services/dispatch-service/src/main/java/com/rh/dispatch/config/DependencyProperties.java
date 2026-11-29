package com.rh.dispatch.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 依赖服务地址与超时（前缀 {@code rh.deps}）。
 *
 * <p>A/B/D 尚未交付时统一指向 {@code tools/contract-mock:18080}；交付后只改 base-url，
 * 业务代码与契约不变（service-catalog §4.7 超时矩阵）。</p>
 */
@ConfigurationProperties(prefix = "rh.deps")
public class DependencyProperties {

    private final Endpoint user = new Endpoint("http://localhost:18080", 300, 1000, 1000);
    private final Endpoint order = new Endpoint("http://localhost:18080", 300, 2000, 5000);
    private final Endpoint pricing = new Endpoint("http://localhost:18080", 300, 2000, 2000);
    private final Endpoint notify = new Endpoint("http://localhost:8095", 300, 1000, 1000);

    public Endpoint getUser() {
        return user;
    }

    public Endpoint getOrder() {
        return order;
    }

    public Endpoint getPricing() {
        return pricing;
    }

    public Endpoint getNotify() {
        return notify;
    }

    public static class Endpoint {
        private String baseUrl;
        private int connectTimeoutMs;
        private int readTimeoutMs;
        /** 写操作（如接单）单独的超时，读超时通常更短。 */
        private int writeReadTimeoutMs;

        public Endpoint() {
        }

        public Endpoint(String baseUrl, int connectTimeoutMs, int readTimeoutMs, int writeReadTimeoutMs) {
            this.baseUrl = baseUrl;
            this.connectTimeoutMs = connectTimeoutMs;
            this.readTimeoutMs = readTimeoutMs;
            this.writeReadTimeoutMs = writeReadTimeoutMs;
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

        public int getWriteReadTimeoutMs() {
            return writeReadTimeoutMs;
        }

        public void setWriteReadTimeoutMs(int writeReadTimeoutMs) {
            this.writeReadTimeoutMs = writeReadTimeoutMs;
        }
    }
}
