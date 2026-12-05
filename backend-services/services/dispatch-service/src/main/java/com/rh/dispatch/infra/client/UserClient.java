package com.rh.dispatch.infra.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.dispatch.domain.port.DriverQualificationPort;
import com.rh.dispatch.domain.port.QualificationView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * 司机资格（IF-02）HTTP 适配器 → B 的 user-service {@code GET /internal/v1/drivers/{id}/qualification}。
 */
@Component
public class UserClient implements DriverQualificationPort {

    private static final Logger log = LoggerFactory.getLogger(UserClient.class);
    private static final String SERVICE = "user-service";

    private final RestClient client;
    private final ObjectMapper objectMapper;
    private final CallerHeaders callerHeaders;

    public UserClient(@Qualifier("userRestClient") RestClient client, ObjectMapper objectMapper,
                      CallerHeaders callerHeaders) {
        this.client = client;
        this.objectMapper = objectMapper;
        this.callerHeaders = callerHeaders;
    }

    @Override
    public Optional<QualificationView> get(String driverId) {
        try {
            String body = client.get()
                    .uri("/internal/v1/drivers/{driverId}/qualification", driverId)
                    .headers(callerHeaders.internalConsumer())
                    .retrieve()
                    .body(String.class);

            JsonNode data = UpstreamSupport.unwrap(body, objectMapper, SERVICE);
            if (data == null || data.isNull() || data.isMissingNode()) {
                return Optional.empty();
            }
            return Optional.of(toView(driverId, data));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                return Optional.empty();
            }
            throw UpstreamSupport.failure(SERVICE, "qualification", ex);
        } catch (RestClientException ex) {
            throw UpstreamSupport.failure(SERVICE, "qualification", ex);
        }
    }

    private QualificationView toView(String driverId, JsonNode data) {
        Set<String> cities = new LinkedHashSet<>();
        JsonNode cityNodes = data.path("operableCityCodes");
        if (cityNodes.isArray()) {
            cityNodes.forEach(node -> cities.add(node.asText()));
        }
        String status = data.path("status").asText(data.path("qualificationStatus").asText("UNSUBMITTED"));
        log.debug("司机资格 driverId={} status={} disabled={}", driverId, status, data.path("disabled").asBoolean());
        return new QualificationView(
                data.path("driverId").asText(driverId),
                status,
                data.path("disabled").asBoolean(false),
                data.path("carId").asText(null),
                data.path("plateNo").asText(null),
                data.path("carType").asText(null),
                cities,
                data.path("version").asLong(0L));
    }
}
