package com.rh.dispatch.infra.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.dispatch.domain.port.AcceptResult;
import com.rh.dispatch.domain.port.OrderBrief;
import com.rh.dispatch.domain.port.OrderPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 订单（IF-07/08）HTTP 适配器 → A 的 order-service。
 *
 * <p>接单是写操作：5s 超时、<b>不自动重试</b>，由调用方带幂等键重发；409 视为可解释的业务冲突，
 * 直接透出 {@code currentStatus/currentVersion} 供前端刷新后重新决策。</p>
 */
@Component
public class OrderClient implements OrderPort {

    private static final Logger log = LoggerFactory.getLogger(OrderClient.class);
    private static final String SERVICE = "order-service";

    private final RestClient readClient;
    private final RestClient writeClient;
    private final ObjectMapper objectMapper;
    private final CallerHeaders callerHeaders;

    public OrderClient(@Qualifier("orderReadRestClient") RestClient readClient,
                       @Qualifier("orderWriteRestClient") RestClient writeClient,
                       ObjectMapper objectMapper,
                       CallerHeaders callerHeaders) {
        this.readClient = readClient;
        this.writeClient = writeClient;
        this.objectMapper = objectMapper;
        this.callerHeaders = callerHeaders;
    }

    @Override
    public Optional<OrderBrief> findCurrentByDriver(String driverId) {
        try {
            String body = readClient.get()
                    .uri("/api/order/current")
                    .headers(callerHeaders.driverConsumer(driverId))
                    .retrieve()
                    .body(String.class);
            JsonNode data = UpstreamSupport.unwrap(body, objectMapper, SERVICE);
            if (data == null || data.isNull() || data.isMissingNode()) {
                return Optional.empty();
            }
            return Optional.of(toBrief(data));
        } catch (RestClientException ex) {
            throw UpstreamSupport.failure(SERVICE, "order-current", ex);
        }
    }

    @Override
    public Optional<OrderBrief> findById(String orderId) {
        try {
            String body = readClient.get()
                    .uri("/api/order/{orderId}", orderId)
                    .headers(callerHeaders.internalConsumer())
                    .retrieve()
                    .body(String.class);
            JsonNode data = UpstreamSupport.unwrap(body, objectMapper, SERVICE);
            if (data == null || data.isNull() || data.isMissingNode()) {
                return Optional.empty();
            }
            return Optional.of(toBrief(data));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                return Optional.empty();
            }
            throw UpstreamSupport.failure(SERVICE, "order-detail", ex);
        } catch (RestClientException ex) {
            throw UpstreamSupport.failure(SERVICE, "order-detail", ex);
        }
    }

    @Override
    public AcceptResult accept(String orderId, String driverId, long expectedVersion, String idempotencyKey) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", orderId);
        payload.put("action", "ACCEPT");
        payload.put("expectedVersion", expectedVersion);

        try {
            String body = writeClient.put()
                    .uri("/api/order")
                    .headers(callerHeaders.driverConsumer(driverId))
                    .header("Idempotency-Key", idempotencyKey)
                    .body(payload)
                    .retrieve()
                    .body(String.class);

            JsonNode data = UpstreamSupport.unwrap(body, objectMapper, SERVICE);
            int status = data.path("status").asInt(2);
            long version = data.path("version").asLong(expectedVersion + 1);
            log.info("接单成功 orderId={} driverId={} status={} version={}", orderId, driverId, status, version);
            return new AcceptResult.Accepted(status, version);
        } catch (RestClientResponseException ex) {
            int httpStatus = ex.getStatusCode().value();
            if (httpStatus == HttpStatus.CONFLICT.value() || httpStatus == HttpStatus.NOT_FOUND.value()
                    || httpStatus == HttpStatus.UNPROCESSABLE_ENTITY.value()) {
                return toConflict(orderId, ex.getResponseBodyAsString());
            }
            throw UpstreamSupport.failure(SERVICE, "order-accept", ex);
        } catch (RestClientException ex) {
            throw UpstreamSupport.failure(SERVICE, "order-accept", ex);
        }
    }

    private AcceptResult toConflict(String orderId, String body) {
        JsonNode root = null;
        try {
            root = body == null ? null : objectMapper.readTree(body);
        } catch (Exception ignored) {
            // 保持 root = null，走兜底文案
        }
        String code = root == null ? "ORDER_STATE_CONFLICT" : root.path("code").asText("ORDER_STATE_CONFLICT");
        String message = root == null ? "订单状态已变化，请刷新后重试" : root.path("message").asText("订单状态已变化，请刷新后重试");
        JsonNode data = root == null ? null : root.path("data");
        Integer currentStatus = data == null || data.path("currentStatus").isMissingNode()
                ? null : data.path("currentStatus").asInt();
        Long currentVersion = data == null || data.path("currentVersion").isMissingNode()
                ? null : data.path("currentVersion").asLong();
        String currentDriverId = data == null ? null : data.path("driverId").asText(null);
        log.info("接单冲突 orderId={} code={} currentStatus={} currentVersion={}",
                orderId, code, currentStatus, currentVersion);
        return new AcceptResult.Conflict(code, message, currentStatus, currentVersion, currentDriverId);
    }

    private OrderBrief toBrief(JsonNode data) {
        return new OrderBrief(
                data.path("orderId").asText(null),
                data.path("status").asInt(0),
                data.path("statusCode").asText(null),
                data.path("statusName").asText(null),
                data.path("version").asLong(0L),
                data.path("passengerId").asText(null),
                data.path("driverId").asText(null),
                data.path("cityCode").asText(null),
                data.path("originAddress").asText(null),
                data.path("destAddress").asText(null),
                decimal(data, "originLng"),
                decimal(data, "originLat"),
                decimal(data, "destLng"),
                decimal(data, "destLat"),
                data.hasNonNull("estimatedAmountFen") ? data.path("estimatedAmountFen").asLong() : null);
    }

    private BigDecimal decimal(JsonNode data, String field) {
        JsonNode node = data.path(field);
        if (node.isMissingNode() || node.isNull()) {
            return null;
        }
        try {
            return new BigDecimal(node.asText());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
