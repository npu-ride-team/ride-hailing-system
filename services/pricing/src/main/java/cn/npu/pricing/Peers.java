package cn.npu.pricing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import static cn.npu.pricing.PricingError.check;

@Component
class Peers {
    record Identity(Long id, String role) {
        void requireRole(String required) {
            check(required.equals(role), 403, "当前角色无权执行此操作");
        }
    }

    record Route(String routeId, String cityCode, Long distanceMeters, Long durationSeconds, String measurementRef) {
        void checkMeasurements() {
            check(distanceMeters != null && distanceMeters > 0 && distanceMeters <= 1000000 && durationSeconds != null
                && durationSeconds >= 0 && durationSeconds <= 604800, 502, "路线或测量的距离时长无效");
        }
    }

    record Order(Long id, Long passengerId, Long driverId, String status, String quoteId, String cityCode) {
    }

    record Occupancy(Long orders, Long drivers, Long vehicles) {
        boolean empty() {
            check(orders != null && orders >= 0 && drivers != null && drivers >= 0 && vehicles != null && vehicles >= 0,
                502, "城市占用核验结果不完整");
            return orders == 0 && drivers == 0 && vehicles == 0;
        }
    }

    private final RestTemplate http;
    private final String base;
    private final String token;
    private final RouteProtection routes;

    Peers(@Value("${d.peer-url}") String base, @Value("${d.internal-token}") String token, RouteProtection routes) {
        if (token.isBlank()) {
            throw new IllegalStateException("D_INTERNAL_TOKEN required");
        }
        this.base = base.replaceAll("/+$", "");
        this.token = token;
        this.routes = routes;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1500);
        factory.setReadTimeout(2500);
        this.http = new RestTemplate(factory);
    }

    void authorizeInternal(String supplied) {
        check(supplied != null
            && MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8)),
            401, "内部身份无效");
    }

    Identity identity(String bearer) {
        check(bearer != null && bearer.startsWith("Bearer ") && bearer.length() > 7, 401, "需要登录");
        Identity identity = get("/internal/identity", bearer, Identity.class);
        check(identity.id() != null && identity.id() > 0 && identity.role() != null
            && Set.of("ADMIN", "DRIVER", "PASSENGER").contains(identity.role()), 401, "用户身份无效");
        return identity;
    }

    Order order(long id) {
        Order order = get("/internal/orders/" + id, null, Order.class);
        check(order.id() != null && order.id() == id && order.passengerId() != null, 502, "订单依据无效");
        return order;
    }

    Route route(String id) {
        return routes.estimates.call(() -> {
            Route route = get("/internal/routes/" + id, null, Route.class);
            check(id.equals(route.routeId()), 502, "路线标识不符");
            route.checkMeasurements();
            return route;
        });
    }

    Route measurement(long id) {
        return routes.measurements.call(() -> {
            Route route = get("/internal/orders/" + id + "/measurement", null, Route.class);
            route.checkMeasurements();
            check(route.measurementRef() != null && !route.measurementRef().isBlank()
                && route.measurementRef().length() <= 120, 502, "缺少有效行程依据");
            return route;
        });
    }

    Occupancy occupancy(String code) {
        return get("/internal/cities/" + code + "/occupancy", null, Occupancy.class);
    }

    private <T> T get(String path, String bearer, Class<T> cls) {
        var headers = new HttpHeaders();
        headers.set("X-Internal-Token", token);
        String requestId = org.slf4j.MDC.get("requestId");
        if (requestId != null) {
            headers.set("X-Request-Id", requestId);
        }
        if (bearer != null) {
            headers.set(HttpHeaders.AUTHORIZATION, bearer);
        }
        try {
            T body = http.exchange(base + path, HttpMethod.GET, new HttpEntity<>(headers), cls).getBody();
            check(body != null, 502, "依赖服务缺少数据");
            return body;
        } catch (HttpClientErrorException ex) {
            if (bearer != null && ex.getStatusCode().value() == 401) {
                throw new PricingError(401, "身份凭据无效");
            }
            if (ex.getStatusCode().value() == 404) {
                throw new PricingError(404, "依赖资源不存在");
            }
            throw new PricingError(502, "依赖拒绝请求");
        } catch (RestClientException ex) {
            throw new PricingError(503, "依赖暂不可用，请稍后重试");
        }
    }
}
