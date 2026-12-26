package cn.npu.dlab;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Map;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.xxl.job.core.handler.annotation.XxlJob;

import static cn.npu.dlab.Directory.Target.PAYMENT;
import static cn.npu.dlab.Directory.Target.PEER;
import static cn.npu.dlab.Directory.Target.PRICING;

@RestController
class Bridge {
    private final HttpClient http;
    private final String token;
    private final Directory directory;
    private final Traffic traffic;
    private final Broker broker;
    private final Inbox inbox;
    private final ObjectMapper mapper;

    Bridge(HttpClient http, @Value("${D_INTERNAL_TOKEN}") String token, Directory directory, Traffic traffic,
        Broker broker, Inbox inbox, ObjectMapper mapper) {
        if (token.isBlank()) {
            throw new IllegalArgumentException("D_INTERNAL_TOKEN required");
        }
        this.http = http;
        this.token = token;
        this.directory = directory;
        this.traffic = traffic;
        this.broker = broker;
        this.inbox = inbox;
        this.mapper = mapper;
    }

    private void authorize(String supplied) {
        if (!MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    @GetMapping("/ready")
    Map<String, Integer> ready() throws Exception {
        for (var service : Directory.Target.values()) {
            directory.endpoint(service);
        }
        return Map.of("windowLimit", directory.limit());
    }

    @PostMapping("/internal/events")
    void publish(@RequestHeader("X-Internal-Token") String supplied, @RequestBody Inbox.Fact fact) throws Exception {
        authorize(supplied);
        broker.publish(fact);
    }

    @GetMapping("/internal/channel/{kind}/{id}")
    JsonNode status(@RequestHeader("X-Internal-Token") String supplied, @PathVariable String kind,
        @PathVariable String id) {
        authorize(supplied);
        if (!("payments".equals(kind) || "refunds".equals(kind)) || !id.matches("[A-Za-z0-9_-]{1,36}")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return traffic.channelResult(kind, id);
    }

    @Scheduled(fixedDelay = 1000)
    void forward() {
        for (var delivery : inbox.ready()) {
            if (!inbox.claim(delivery.id())) {
                continue;
            }
            try {
                var response = call(PEER, "/internal/events", true, null, delivery.payload(), 3);
                if (response.statusCode() == 200 && mapper.readTree(response.body()).path("acknowledged").asBoolean()) {
                    inbox.sent(delivery.id());
                }
            } catch (Exception ex) {
                LoggerFactory.getLogger(Bridge.class).warn("Pending order acknowledgement for {}", delivery.id());
            }
        }
    }

    @GetMapping(value = "/internal/routes/demo-route", produces = "application/json")
    String route(@RequestHeader("X-Internal-Token") String supplied) throws Exception {
        authorize(supplied);
        String route = traffic.cachedRoute();
        if (route != null) {
            return route;
        }
        var response = call(PEER, "/internal/routes/demo-route", true, null, null, 2);
        if (response.statusCode() != 200) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        var result = mapper.readTree(response.body());
        if (!"demo-route".equals(result.path("routeId").asText()) || result.path("distanceMeters").asLong() <= 0
            || result.path("durationSeconds").asLong() <= 0) {
            throw new IOException("Invalid route fixture");
        }
        traffic.cacheRoute(response.body());
        return response.body();
    }

    @PostMapping("/pricing/api/pricing/quotes")
    ResponseEntity<String> quote(@RequestHeader("Authorization") String bearer, @RequestBody String body)
        throws Exception {
        return submit("quote", PRICING, "/api/pricing/quotes", bearer, body);
    }

    @PostMapping("/payment/api/finance/orders/{id}/payments")
    ResponseEntity<String> pay(@PathVariable long id, @RequestHeader("Authorization") String bearer,
        @RequestBody String body) throws Exception {
        return submit("payment", PAYMENT, "/api/finance/orders/" + id + "/payments", bearer, body);
    }

    @GetMapping("/payment/api/finance/orders/{id}/payments")
    ResponseEntity<String> history(@PathVariable long id, @RequestHeader("Authorization") String bearer)
        throws Exception {
        var response = call(PAYMENT, "/api/finance/orders/" + id + "/payments", false, bearer, null, 12);
        return ResponseEntity.status(response.statusCode()).contentType(MediaType.APPLICATION_JSON)
            .body(response.body());
    }

    private ResponseEntity<String> submit(String operation, Directory.Target target, String path, String bearer,
        String body) throws Exception {
        if (body.length() > 65536) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        }
        var identity = call(PEER, "/internal/identity", true, bearer, null, 2);
        if (identity.statusCode() != 200) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        long actor = mapper.readTree(identity.body()).path("id").asLong();
        if (actor < 1) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (!traffic.allow(operation, actor, directory.limit())) {
            return ResponseEntity.status(429).header("Retry-After", "10").contentType(MediaType.APPLICATION_JSON)
                .body("{\"message\":\"请求过于频繁，请稍后重试\"}");
        }
        // The destination still verifies authorization, order ownership and idempotency.
        var result = call(target, path, false, bearer, body, 12);
        var reply = ResponseEntity.status(result.statusCode()).contentType(MediaType.APPLICATION_JSON);
        result.headers().firstValue("X-Request-Id").ifPresent(id -> reply.header("X-Request-Id", id));
        return reply.body(result.body());
    }

    @XxlJob("dReconcile")
    public void reconcile() throws Exception {
        job("reconcile");
    }

    @XxlJob("dFollowup")
    public void followup() throws Exception {
        job("followup");
    }

    @XxlJob("dRetry")
    public void retry() throws Exception {
        job("retry");
    }

    private void job(String task) throws Exception {
        var result = call(PAYMENT, "/internal/jobs/" + task, true, null, "{}", 210);
        if (result.statusCode() != 200 || !mapper.readTree(result.body()).path("executed").isBoolean()) {
            throw new IOException("Job did not complete");
        }
        LoggerFactory.getLogger(Bridge.class).info("Job {} {}", task, result.body());
    }

    private HttpResponse<String> call(Directory.Target target, String path, boolean internal, String bearer,
        String payload, int timeout) throws Exception {
        var builder =
            HttpRequest.newBuilder(URI.create(directory.endpoint(target) + path)).timeout(Duration.ofSeconds(timeout));
        if (internal) {
            builder.header("X-Internal-Token", token);
        }
        if (bearer != null) {
            builder.header("Authorization", bearer);
        }
        if (payload != null) {
            builder.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(payload));
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @ExceptionHandler({IOException.class, org.springframework.dao.DataAccessException.class})
    ResponseEntity<Map<String, String>> unavailable() {
        return ResponseEntity.status(503).body(Map.of("message", "实验依赖暂不可用"));
    }
}
