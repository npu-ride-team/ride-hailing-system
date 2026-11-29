package com.rh.web3;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * Web 横切自动装配。三个 C 侧服务只需引入 {@code rh-web3} 依赖并在 yml 中配置
 * {@code rh.auth.*} / {@code rh.internal.*} 即可获得：traceId、统一异常、身份解析、内部令牌守卫。
 *
 * <p>安全兜底：{@code prod} profile 下若仍配置为 {@code dev-headers} 模式，启动直接失败，
 * 避免把"任意伪造身份"的调试入口带上线（service-catalog §4.2、§9）。</p>
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties({RhAuthProperties.class, RhInternalProperties.class})
public class RhWebAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public TraceIdFilter rhTraceIdFilter() {
        return new TraceIdFilter();
    }

    @Bean
    @ConditionalOnMissingBean
    public GlobalExceptionHandler rhGlobalExceptionHandler() {
        return new GlobalExceptionHandler();
    }

    @Bean
    public FilterRegistrationBean<TraceIdFilter> rhTraceIdFilterRegistration(TraceIdFilter filter) {
        FilterRegistrationBean<TraceIdFilter> registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<InternalTokenFilter> rhInternalTokenFilterRegistration(
            RhInternalProperties properties, ObjectMapper objectMapper) {
        FilterRegistrationBean<InternalTokenFilter> registration =
                new FilterRegistrationBean<>(new InternalTokenFilter(properties, objectMapper));
        registration.addUrlPatterns("/internal/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 15);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<AuthFilter> rhAuthFilterRegistration(
            RhAuthProperties properties, ObjectMapper objectMapper) {
        FilterRegistrationBean<AuthFilter> registration =
                new FilterRegistrationBean<>(new AuthFilter(properties, objectMapper));
        registration.addUrlPatterns("/api/*", "/dev-api/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return registration;
    }

    @Bean
    public WebMvcConfigurer rhAuthArgumentResolverConfigurer() {
        return new WebMvcConfigurer() {
            @Override
            public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
                resolvers.add(new AuthContextArgumentResolver());
            }
        };
    }

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer rhJacksonCustomizer() {
        return builder -> builder
                .serializationInclusion(JsonInclude.Include.NON_NULL)
                .failOnUnknownProperties(false);
    }

    @Bean
    public ProdSafetyGuard rhProdSafetyGuard(Environment environment, RhAuthProperties authProperties) {
        return new ProdSafetyGuard(environment, authProperties);
    }

    /** 生产环境安全校验。 */
    public static class ProdSafetyGuard {

        private final Environment environment;
        private final RhAuthProperties authProperties;

        ProdSafetyGuard(Environment environment, RhAuthProperties authProperties) {
            this.environment = environment;
            this.authProperties = authProperties;
        }

        @PostConstruct
        void verify() {
            boolean prod = List.of(environment.getActiveProfiles()).contains("prod");
            if (prod && authProperties.getMode() == RhAuthProperties.Mode.DEV_HEADERS) {
                throw new IllegalStateException(
                        "prod profile 禁止使用 rh.auth.mode=dev-headers（可伪造任意身份），请改为 gateway");
            }
        }
    }
}
