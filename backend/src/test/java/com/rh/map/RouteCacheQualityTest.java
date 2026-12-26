package com.rh.map;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.map.config.MapProperties;
import com.rh.map.domain.model.GeoPoint;
import com.rh.map.domain.model.RoutePlan;
import com.rh.map.domain.model.RouteView;
import com.rh.map.domain.port.GeoProviderPort;
import com.rh.map.domain.service.RouteService;
import com.rh.map.infra.cache.CacheStore;
import com.rh.map.infra.persistence.RouteCacheRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RouteCacheQualityTest {
    private final GeoProviderPort provider = mock(GeoProviderPort.class);
    private final CacheStore cache = mock(CacheStore.class);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final GeoPoint start = new GeoPoint(108.94, 34.34);
    private final GeoPoint end = new GeoPoint(108.99, 34.36);
    private final RoutePlan plan = new RoutePlan(6000, 750, List.of(start, end), "TEST");
    private final RouteService routes;

    RouteCacheQualityTest() {
        var source = new DriverManagerDataSource(
            "jdbc:h2:mem:route_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa",
            "");
        new ResourceDatabasePopulator(new ClassPathResource("schema-c.sql")).execute(source);
        var properties = new MapProperties();
        properties.getRoute().setDbTtlSeconds(120);
        routes =
            new RouteService(provider, new RouteCacheRepository(new JdbcTemplate(source)), cache, json, properties);
    }

    private RouteView query() {
        return routes.plan(start.lng(), start.lat(), end.lng(), end.lat(), "0");
    }

    @Test
    void concurrentColdMissLoadsOnceAndFailureDoesNotPoisonFutureRequests() throws Exception {
        when(provider.route(start, end, "0")).thenThrow(new BizException(ErrorCode.ROUTE_UNAVAILABLE)).thenReturn(plan);
        assertThrows(BizException.class, this::query);
        reset(provider);
        when(provider.route(start, end, "0")).thenAnswer(invocation -> {
            Thread.sleep(80);
            return plan;
        });
        var barrier = new CyclicBarrier(12);
        try (var pool = Executors.newFixedThreadPool(12)) {
            var requests = java.util.stream.IntStream.range(0, 12).mapToObj(i -> pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return query().routeId();
            })).toList();
            String first = requests.getFirst().get(8, TimeUnit.SECONDS);
            for (var request : requests) {
                assertEquals(first, request.get(8, TimeUnit.SECONDS));
            }
        }
        verify(provider, times(1)).route(start, end, "0");
        verify(cache, atLeastOnce()).put(anyString(), anyString(),
            argThat(ttl -> ttl.isPositive() && ttl.compareTo(Duration.ofSeconds(120)) <= 0));
    }

    @Test
    void validRouteIdWithWrongFareInputOrKeyCannotReplacePersistedRoute() throws Exception {
        when(provider.route(any(), any(), any())).thenReturn(plan);
        var original = query();
        var wrong = new RouteView(original.routeId(), 1, 1, original.polyline(), true, "TEST", original.expiresAt());
        when(cache.get(anyString())).thenReturn(Optional.of(json.writeValueAsString(wrong)));
        assertEquals(6000, query().distanceMeters());
        when(cache.get(anyString())).thenReturn(Optional.of(json.writeValueAsString(original)));
        assertTrue(query().cached());
        assertNotEquals(original.routeId(), routes.plan(108.94, 34.34, 108.99, 34.36, "1").routeId());
        verify(provider, times(2)).route(any(), any(), any());
    }
}
