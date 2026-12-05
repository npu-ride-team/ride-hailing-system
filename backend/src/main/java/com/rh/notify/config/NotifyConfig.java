package com.rh.notify.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** 推送模块参数绑定。{@code Clock} 由统一应用配置提供，避免多个模块重复注册。 */
@Configuration
@EnableConfigurationProperties(NotifyProperties.class)
public class NotifyConfig {
}
