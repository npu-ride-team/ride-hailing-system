package cn.npu.payment;

import java.time.Duration;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@Component
class Peers {
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    record Actor(long id, String role) {
        void require(String expected) {
            if (!expected.equals(role)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前身份无权执行此操作");
            }
        }
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    record Order(long id, long passengerId, long driverId, String status) {
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    record Bill(String id, long orderId, long passengerId, long amountFen) {
    }

    private final RestTemplate http;
    private final ObjectMapper mapper;
    private final ObjectReader channelReader;
    private final String peer, pricing, token;

    Peers(RestTemplateBuilder builder, ObjectMapper mapper, @Value("${peer.url}") String peer,
        @Value("${pricing.url}") String pricing, @Value("${internal.token}") String token) {
        if (!StringUtils.hasText(token)) {
            throw new IllegalStateException("D_INTERNAL_TOKEN is required");
        }
        this.mapper = mapper;
        this.channelReader = ChannelFact.reader(mapper);
        this.http = builder.connectTimeout(Duration.ofSeconds(2)).readTimeout(Duration.ofSeconds(3)).build();
        this.peer = peer;
        this.pricing = pricing;
        this.token = token;
    }

    Actor identity(String bearer) {
        if (bearer == null || !bearer.startsWith("Bearer ")) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        Actor actor = call(peer + "/internal/identity", HttpMethod.GET, bearer, null, Actor.class);
        if (actor == null || actor.id <= 0 || actor.role == null) {
            throw unavailable();
        }
        return actor;
    }

    void reauth(String bearer, String password) {
        if (password == null || password.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请输入二次验证密码");
        }
        var answer = call(peer + "/internal/reauth", HttpMethod.POST, bearer, Map.of("password", password), Map.class);
        if (!Boolean.TRUE.equals(answer.get("verified"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "二次验证失败");
        }
    }

    Order order(long id) {
        return call(peer + "/internal/orders/" + id, HttpMethod.GET, null, null, Order.class);
    }

    Bill bill(long id) {
        return call(pricing + "/internal/bills/" + id, HttpMethod.GET, null, null, Bill.class);
    }

    void publish(Object event) {
        call(peer + "/internal/events", HttpMethod.POST, null, event, Void.class);
    }

    record Payout(String withdrawalId, long ownerId, long amountFen, String accountLabel) {
    }

    record Receipt(String withdrawalId, long ownerId, long amountFen, String status) {
    }

    String payOut(Payout requested) {
        Receipt received = call(peer + "/internal/channel/withdrawals/" + requested.withdrawalId(), HttpMethod.PUT,
            null, requested, Receipt.class);
        if (received == null || !requested.withdrawalId().equals(received.withdrawalId())
            || requested.ownerId() != received.ownerId() || requested.amountFen() != received.amountFen()) {
            throw unavailable();
        }
        return received.status();
    }

    ChannelFact channelStatus(String kind, String id) {
        byte[] body = call(peer + "/internal/channel/" + kind + "/" + id, HttpMethod.GET, null, null, byte[].class);
        if (body == null || body.length > 4096) {
            throw unavailable();
        }
        try {
            return channelReader.readValue(body);
        } catch (tools.jackson.core.JacksonException invalid) {
            throw unavailable();
        }
    }

    private <T> T call(String url, HttpMethod method, String bearer, Object body, Class<T> type) {
        var headers = new HttpHeaders();
        headers.set("X-Internal-Token", token);
        String trace = org.slf4j.MDC.get("requestId");
        if (trace != null) {
            headers.set("X-Request-Id", trace);
        }
        if (bearer != null) {
            headers.set(HttpHeaders.AUTHORIZATION, bearer);
        }
        try {
            // The HTTP/1.0 fixture requires a fixed-length body, including for reauthentication.
            byte[] payload = null;
            if (body != null) {
                payload = mapper.writeValueAsBytes(body);
                headers.setContentType(MediaType.APPLICATION_JSON);
                headers.setContentLength(payload.length);
            }
            var response = http.exchange(url, method, new HttpEntity<>(payload, headers), type);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw unavailable();
            }
            return response.getBody();
        } catch (HttpClientErrorException error) {
            if (error.getStatusCode() == HttpStatus.UNAUTHORIZED || error.getStatusCode() == HttpStatus.FORBIDDEN) {
                throw new ResponseStatusException(error.getStatusCode(), "凭证或资源权限无效");
            }
            if (error.getStatusCode() == HttpStatus.NOT_FOUND) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "所需的订单或账单不存在");
            }
            throw unavailable();
        } catch (RestClientException error) {
            throw unavailable();
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "依赖服务暂时不可用");
    }
}
