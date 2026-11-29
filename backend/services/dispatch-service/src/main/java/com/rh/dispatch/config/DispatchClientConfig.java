package com.rh.dispatch.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;

/**
 * 依赖服务 HTTP 客户端与时钟。
 *
 * <p>超时按调用类型区分（service-catalog §4.7）：查询 1—2s，接单写操作 5s 且<b>不自动重试</b>；
 * 重试语义由调用方（outbox / 前端）负责，避免写操作被重试成两次业务事实。</p>
 */
@Configuration
@EnableConfigurationProperties({DispatchProperties.class, DependencyProperties.class})
public class DispatchClientConfig {

    @Bean
    public Clock clock() {
        // 统一用 UTC 时钟；"今日"由 Times.today(clock) 换算到 Asia/Shanghai
        return Clock.systemUTC();
    }

    @Bean
    public RestClient userRestClient(DependencyProperties properties) {
        return build(properties.getUser(), properties.getUser().getReadTimeoutMs());
    }

    @Bean
    public RestClient orderReadRestClient(DependencyProperties properties) {
        return build(properties.getOrder(), properties.getOrder().getReadTimeoutMs());
    }

    @Bean
    public RestClient orderWriteRestClient(DependencyProperties properties) {
        return build(properties.getOrder(), properties.getOrder().getWriteReadTimeoutMs());
    }

    @Bean
    public RestClient pricingRestClient(DependencyProperties properties) {
        return build(properties.getPricing(), properties.getPricing().getReadTimeoutMs());
    }

    @Bean
    public RestClient notifyRestClient(DependencyProperties properties) {
        return build(properties.getNotify(), properties.getNotify().getReadTimeoutMs());
    }

    private RestClient build(DependencyProperties.Endpoint endpoint, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(Math.max(endpoint.getConnectTimeoutMs(), 100)));
        factory.setReadTimeout(Duration.ofMillis(Math.max(readTimeoutMs, 100)));
        return RestClient.builder()
                .baseUrl(endpoint.getBaseUrl())
                .requestFactory(factory)
                .build();
    }
}
