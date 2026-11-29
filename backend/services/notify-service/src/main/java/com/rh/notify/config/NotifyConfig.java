package com.rh.notify.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/** 基础配置：参数绑定与可注入时钟（测试可用固定时钟验证心跳与过期）。 */
@Configuration
@EnableConfigurationProperties(NotifyProperties.class)
public class NotifyConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
