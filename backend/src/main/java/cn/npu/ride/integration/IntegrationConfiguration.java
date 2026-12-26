package cn.npu.ride.integration;

import java.time.Clock;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.rh.dispatch.api.LocationController;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.web3.AuthContext;
import com.rh.web3.IdentityTokenResolver;

import cn.npu.ride.AuthService;

/**
 * 统一后端的基础装配。
 *
 * <p>
 * 原先分属三个微服务的时钟、配置绑定和身份扩展点，在这里各保留一份； 模块内部仍然只依赖接口，不直接依赖 {@link AuthService}。
 * </p>
 */
@Configuration
@EnableConfigurationProperties(DispatchProperties.class)
public class IntegrationConfiguration {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public LocationController.TripActivity tripActivity(AuthService auth) {
        return (authorization, driverId) -> auth.extendActiveSession(authorization, Long.parseLong(driverId));
    }

    @Bean
    public com.rh.notify.domain.service.ConnectionRegistry.SessionCheck streamSessions(AuthService auth) {
        return auth::activeSession;
    }

    @Bean
    public IdentityTokenResolver identityTokenResolver(AuthService auth) {
        return token -> {
            AuthService.User user = auth.userByToken(token);
            if (user == null) {
                return null;
            }
            String terminal = switch (user.role()) {
                case "DRIVER" -> "driver";
                case "ADMIN" -> "admin";
                default -> "passenger";
            };
            return new AuthContext(Long.toString(user.id()), user.role(), terminal, AuthService.sessionRef(token));
        };
    }
}
