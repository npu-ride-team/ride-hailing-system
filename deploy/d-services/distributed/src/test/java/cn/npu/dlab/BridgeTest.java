package cn.npu.dlab;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.xxl.job.core.handler.annotation.XxlJob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BridgeTest {
    private final Directory directory = mock(Directory.class);
    private final Traffic traffic = mock(Traffic.class);
    private final Bridge bridge = new Bridge(HttpClient.newHttpClient(), "fixture", directory, traffic,
        mock(Broker.class), mock(Inbox.class), new ObjectMapper());
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private HttpServer server;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requests.add(path);
            String key = exchange.getRequestHeaders().getFirst("X-Internal-Token");
            boolean allowed = path.startsWith("/internal/") ? "fixture".equals(key) : key == null;
            String data = switch (path) {
                case "/internal/identity" -> "{\"id\":17,\"role\":\"PASSENGER\"}";
                case "/api/pricing/quotes" -> "{\"amountFen\":1500}";
                case "/internal/routes/demo-route" ->
                    "{\"routeId\":\"demo-route\",\"distanceMeters\":5000,\"durationSeconds\":600}";
                default -> "{\"executed\":true}";
            };
            exchange.getRequestBody().readAllBytes();
            byte[] result = data.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(allowed ? 200 : 403, result.length);
            exchange.getResponseBody().write(result);
            exchange.close();
        });
        server.start();
        for (var target : Directory.Target.values()) {
            when(directory.endpoint(target)).thenReturn("http://127.0.0.1:" + server.getAddress().getPort());
        }
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void controlledQuotePathGetsVerifiedActorAndNeverForwardsTokenToPublicService() throws Exception {
        when(directory.limit()).thenReturn(1);
        when(traffic.allow("quote", 17, 1)).thenReturn(true, false);
        assertEquals(200, bridge.quote("Bearer test", "{}").getStatusCode().value());
        assertEquals(429, bridge.quote("Bearer test", "{}").getStatusCode().value());
        assertEquals(List.of("/internal/identity", "/api/pricing/quotes", "/internal/identity"), requests);
    }

    @Test
    void routeCacheAndXxlJobsReachTheCorrectPaths() throws Exception {
        var value = bridge.route("fixture");
        verify(traffic).cacheRoute(value);
        when(traffic.cachedRoute()).thenReturn(value);
        assertEquals(value, bridge.route("fixture"));
        Set<String> handlers = new TreeSet<>();
        for (var method : Bridge.class.getDeclaredMethods()) {
            var job = method.getAnnotation(XxlJob.class);
            if (job != null) {
                handlers.add(job.value());
                method.invoke(bridge);
            }
        }
        assertEquals(Set.of("dReconcile", "dFollowup", "dRetry"), handlers);
        assertEquals(4, requests.size());
        assertEquals(Set.of("/internal/routes/demo-route", "/internal/jobs/reconcile", "/internal/jobs/followup",
            "/internal/jobs/retry"), Set.copyOf(requests));
    }
}
