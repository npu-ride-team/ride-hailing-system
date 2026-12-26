package cn.npu.pricing;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RouteProtectionTests {
    @Test
    void openCircuitAllowsOneProbeAfterCooldownAndThenResumes() {
        Clock clock = mock(Clock.class);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(Instant.EPOCH);
        var config = RouteProtection.breakerConfig(2, 50, Duration.ofSeconds(10), clock);
        var gate = new RouteProtection.Gate("estimate-test", 2, config);
        for (int i = 0; i < 2; i++) {
            var failure = assertThrows(PricingError.class, () -> gate.call(() -> {
                throw new PricingError(503, "upstream unavailable");
            }));
            assertEquals(503, failure.status);
        }
        assertEquals("OPEN", gate.snapshot().state());
        assertEquals(503,
            assertThrows(PricingError.class, () -> gate.call(() -> fail("open circuit contacted C"))).status);

        doReturn(Instant.EPOCH.plusSeconds(11)).when(clock).instant();
        doReturn(11000L).when(clock).millis();
        assertEquals("recovered", gate.call(() -> {
            assertEquals("HALF_OPEN", gate.snapshot().state());
            return "recovered";
        }));
        assertEquals("CLOSED", gate.snapshot().state());
        assertEquals(2, gate.snapshot().dependencyFailures());
        assertEquals(1, gate.snapshot().openRejections());
    }

    @Test
    void saturatedEstimateCapacityDoesNotConsumeMeasurementCapacity() throws Exception {
        var routes = new RouteProtection(1, 1, 2, 50, 10);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var first = pool.submit(() -> routes.estimates.call(() -> {
                entered.countDown();
                try {
                    return release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(503, assertThrows(PricingError.class,
                () -> routes.estimates.call(() -> fail("full bulkhead contacted C"))).status);
            assertEquals("measured", routes.measurements.call(() -> "measured"));
            assertEquals(1, routes.estimates.snapshot().capacityRejections());
            assertEquals(0, routes.estimates.snapshot().dependencyFailures());
            release.countDown();
            assertTrue(first.get(5, TimeUnit.SECONDS));
            assertEquals(1, routes.estimates.snapshot().availablePermits());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void missingRoutesDoNotTripBreakerAndEstimateOutageDoesNotBlockIdentityOrMeasurement() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var routeStatus = new AtomicInteger(404);
        var routeRequests = new AtomicInteger();
        server.createContext("/internal/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body;
            int status = 200;
            if (path.startsWith("/internal/routes/")) {
                routeRequests.incrementAndGet();
                status = routeStatus.get();
                body = "{}";
            } else if (path.equals("/internal/orders/1/measurement")) {
                body =
                    "{\"routeId\":\"r\",\"cityCode\":\"XIAN\",\"distanceMeters\":7000,\"durationSeconds\":1200,\"measurementRef\":\"m\"}";
            } else if (path.equals("/internal/identity")) {
                body = "{\"id\":1,\"role\":\"PASSENGER\"}";
            } else {
                body = "{}";
                status = 404;
            }
            byte[] json = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, json.length);
            exchange.getResponseBody().write(json);
            exchange.close();
        });
        server.start();
        try {
            var routes = new RouteProtection(2, 1, 2, 50, 10);
            var peers = new Peers("http://127.0.0.1:" + server.getAddress().getPort(), "test-internal", routes);
            for (int i = 0; i < 3; i++) {
                assertEquals(404, assertThrows(PricingError.class, () -> peers.route("r")).status);
            }
            assertEquals(0, routes.estimates.snapshot().dependencyFailures());
            routeStatus.set(503);
            for (int i = 0; i < 3; i++) {
                assertEquals(503, assertThrows(PricingError.class, () -> peers.route("r")).status);
            }
            assertEquals(5, routeRequests.get());
            assertEquals("OPEN", routes.estimates.snapshot().state());
            assertEquals("PASSENGER", peers.identity("Bearer passenger").role());
            assertEquals("m", peers.measurement(1).measurementRef());
        } finally {
            server.stop(0);
        }
    }
}
