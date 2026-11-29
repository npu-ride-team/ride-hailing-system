package com.rh.dispatch.infra.client;

import com.rh.web3.RhAuthProperties;
import com.rh.web3.RhInternalProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

/**
 * 构造调用下游所需的身份头。
 *
 * <p>两种模式：网关未就绪时用 {@code X-Dev-*}（本地联调），网关就绪后由网关注入
 * {@code X-Auth-* }。服务间内部接口只需 {@code X-Internal-Token}。</p>
 */
@Component
public class CallerHeaders {

    private final RhAuthProperties authProperties;
    private final RhInternalProperties internalProperties;

    public CallerHeaders(RhAuthProperties authProperties, RhInternalProperties internalProperties) {
        this.authProperties = authProperties;
        this.internalProperties = internalProperties;
    }

    public HttpHeaders internal() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Internal-Token", internalProperties.getToken());
        return headers;
    }

    public HttpHeaders asUser(String userId, String role, String terminal) {
        HttpHeaders headers = new HttpHeaders();
        if (authProperties.getMode() == RhAuthProperties.Mode.DEV_HEADERS) {
            headers.set(authProperties.getDevUserIdHeader(), userId);
            headers.set(authProperties.getDevRoleHeader(), role);
            headers.set(authProperties.getDevTerminalHeader(), terminal);
        } else {
            headers.set(authProperties.getGatewayUserIdHeader(), userId);
            headers.set(authProperties.getGatewayRoleHeader(), role);
            headers.set(authProperties.getGatewayTerminalHeader(), terminal);
        }
        return headers;
    }

    public HttpHeaders asDriver(String driverId) {
        return asUser(driverId, "DRIVER", "driver");
    }

    /** RestClient 的 {@code headers(...)} 需要 Consumer，这里做适配。 */
    public java.util.function.Consumer<HttpHeaders> internalConsumer() {
        return headers -> headers.addAll(internal());
    }

    public java.util.function.Consumer<HttpHeaders> driverConsumer(String driverId) {
        return headers -> headers.addAll(asDriver(driverId));
    }
}
