package com.rh.dispatch.infra.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.dispatch.domain.port.NotifyPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 推送（IF-10）HTTP 适配器 → notify-service {@code POST /api/push}。
 *
 * <p>只允许内部调用；重试由 outbox 负责，这里不自作主张重试（避免一次拒单被重复推送）。</p>
 */
@Component
public class NotifyClient implements NotifyPort {

    private static final Logger log = LoggerFactory.getLogger(NotifyClient.class);
    private static final String SERVICE = "notify-service";

    private final RestClient client;
    private final ObjectMapper objectMapper;
    private final CallerHeaders callerHeaders;

    public NotifyClient(@Qualifier("notifyRestClient") RestClient client, ObjectMapper objectMapper,
                        CallerHeaders callerHeaders) {
        this.client = client;
        this.objectMapper = objectMapper;
        this.callerHeaders = callerHeaders;
    }

    @Override
    public Receipt push(Command command) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", command.eventId());
        body.put("eventType", command.eventType());
        body.put("orderId", command.orderId());
        body.put("bizVersion", command.bizVersion());
        body.put("producer", "dispatch-service");
        List<Map<String, String>> targets = command.targets().stream()
                .map(target -> Map.of("userId", target.userId(), "role", target.role()))
                .toList();
        body.put("targets", targets);
        body.put("payload", command.payload());

        try {
            String response = client.post()
                    .uri("/api/push")
                    .headers(callerHeaders.internalConsumer())
                    .body(body)
                    .retrieve()
                    .body(String.class);
            JsonNode data = UpstreamSupport.unwrap(response, objectMapper, SERVICE);
            return new Receipt(
                    data.path("accepted").asInt(0),
                    data.path("delivered").asInt(0),
                    data.path("offline").asInt(0),
                    data.path("replayed").asBoolean(false));
        } catch (RestClientException ex) {
            log.warn("推送失败 eventId={} error={}", command.eventId(), ex.getMessage());
            throw UpstreamSupport.failure(SERVICE, "push", ex);
        }
    }
}
