package com.rh.map.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * HTTP 客户端配置。刻意不使用 LoadBalancer / OpenFeign：
 * 当前没有注册中心，连接地址由环境变量给死，超时显式可控（service-catalog §4.7）。
 */
@Configuration
@EnableConfigurationProperties(MapProperties.class)
public class MapClientConfig {

    @Bean
    public RestClient amapRestClient(MapProperties properties) {
        MapProperties.Amap amap = properties.getAmap();

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(amap.getConnectTimeoutMs()));
        // 统一用较长的读超时（路线规划最慢），其余接口本身很快，多给的余量不会造成实际延迟
        factory.setReadTimeout(Duration.ofMillis(Math.max(amap.getReadTimeoutMs(), amap.getRouteReadTimeoutMs())));

        return RestClient.builder()
                .baseUrl(amap.getBaseUrl())
                .requestFactory(factory)
                .build();
    }
}
