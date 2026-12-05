package com.rh.dispatch.infra.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.dispatch.domain.port.CityCatalogPort;
import com.rh.dispatch.domain.port.OpenCityView;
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
 * 开城状态（IF-03）HTTP 适配器 → D 的 pricing-service
 * {@code GET /internal/v1/cities/{cityCode}/availability}。
 */
@Component
public class CityClient implements CityCatalogPort {

    private static final String SERVICE = "pricing-service";

    private final RestClient client;
    private final ObjectMapper objectMapper;
    private final CallerHeaders callerHeaders;

    public CityClient(@Qualifier("pricingRestClient") RestClient client, ObjectMapper objectMapper,
                      CallerHeaders callerHeaders) {
        this.client = client;
        this.objectMapper = objectMapper;
        this.callerHeaders = callerHeaders;
    }

    @Override
    public Optional<OpenCityView> get(String cityCode) {
        try {
            String body = client.get()
                    .uri("/internal/v1/cities/{cityCode}/availability", cityCode)
                    .headers(callerHeaders.internalConsumer())
                    .retrieve()
                    .body(String.class);

            JsonNode data = UpstreamSupport.unwrap(body, objectMapper, SERVICE);
            if (data == null || data.isNull() || data.isMissingNode()) {
                return Optional.empty();
            }
            Set<String> carTypes = new LinkedHashSet<>();
            JsonNode types = data.path("carTypes");
            if (types.isArray()) {
                types.forEach(node -> carTypes.add(node.asText()));
            }
            return Optional.of(new OpenCityView(
                    data.path("cityCode").asText(cityCode),
                    data.path("name").asText(""),
                    data.path("opened").asBoolean(false),
                    data.path("ruleVersion").asText(null),
                    carTypes));
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                return Optional.empty();
            }
            throw UpstreamSupport.failure(SERVICE, "city-availability", ex);
        } catch (RestClientException ex) {
            throw UpstreamSupport.failure(SERVICE, "city-availability", ex);
        }
    }
}
