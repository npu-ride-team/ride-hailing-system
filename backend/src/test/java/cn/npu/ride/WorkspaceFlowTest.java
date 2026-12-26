package cn.npu.ride;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.dispatch.api.LocationController;
import com.rh.dispatch.api.dto.Requests;
import com.rh.dispatch.domain.service.LocationService;
import com.rh.web3.AuthContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    properties = "spring.datasource.url=jdbc:h2:mem:desk;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Transactional
class WorkspaceFlowTest {
    @Autowired
    JdbcTemplate db;
    @Autowired
    AuthService auth;
    @Autowired
    ServiceAreas areas;
    @Autowired
    PricingService fares;
    @Autowired
    OrderService orders;
    @Autowired
    JourneyService journey;
    @Autowired
    OrderJournal journal;
    @Autowired
    Inbox inbox;
    @Autowired
    org.springframework.beans.factory.ObjectProvider<DriverPresence> presenceProvider;
    @Autowired
    org.springframework.beans.factory.ObjectProvider<Inbox> inboxProvider;
    @Autowired
    QualityIndexes indexes;
    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    private AuthService.User rider, driver, admin, other;
    private final Map<Long, String> tokens = new HashMap<>();
    private final String password = UUID.randomUUID().toString();

    @BeforeAll
    void users() {
        auth.bootstrapAdmin("desk_admin", password);
        rider = auth.register("desk_rider", password, "PASSENGER");
        driver = auth.register("desk_driver", password, "DRIVER");
        other = auth.register("desk_other", password, "PASSENGER");
        for (String name : List.of("desk_rider", "desk_driver", "desk_other", "desk_admin")) {
            var token = "Bearer " + auth.login(name, password).get("token");
            var user = auth.user(token);
            tokens.put(user.id(), token);
            if (user.role().equals("ADMIN")) {
                admin = user;
            }
        }
    }

    private com.fasterxml.jackson.databind.JsonNode call(AuthService.User u, MockHttpServletRequestBuilder req,
        Object body, int code) throws Exception {
        if (body != null) {
            req.contentType("application/json").content(json.writeValueAsString(body));
        }
        var response = mvc.perform(req.header("Authorization", tokens.get(u.id()))).andExpect(status().is(code))
            .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(response);
    }

    @Test
    void onlyAdminSeesAggregatedSupplyAndBusiness() throws Exception {
        order(301, "WAITING");
        order(302, "CANCELLED");
        var center = areas.one("XIAN");
        db.update("UPDATE ride_orders SET city=?,origin_lng=?,origin_lat=? WHERE id=301", center.name(), center.lng(),
            center.lat());
        var now = com.rh.common.time.Times.toDb(java.time.Instant.now());
        for (int i = 0; i < 3; i++) {
            db.update(
                """
                    INSERT INTO t_driver_work_status(driver_id,work_status,operating_city_codes,last_lng,last_lat,last_fix_at,created_at,updated_at)
                    VALUES(?,?,?,?,?,?,?,?)
                    """,
                "map-test-" + i, i == 1 ? "BUSY" : "ONLINE", "[\"XIAN\"]", center.lng(), center.lat(),
                i == 2 ? now.minusMinutes(5) : now, now, now);
        }
        String map = "/api/operations/supply?city=XIAN";
        call(driver, get(map), null, 403);
        var supply = call(admin, get(map), null, 200);
        assertEquals(1, supply.at("/cells/0/idle").asInt());
        assertEquals(1, supply.at("/cells/0/busy").asInt());
        assertEquals(1, supply.at("/cells/0/waiting").asInt());
        assertEquals(1, supply.path("excludedDrivers").asInt());
        assertFalse(supply.toString().contains("map-test"));
        String report = "/api/operations/business";
        call(rider, get(report), null, 403);
        call(admin, get(report + "?from=2020-01-01&to=2020-03-01"), null, 400);
        var data = call(admin, get(report), null, 200);
        int placed = 0, cancelled = 0;
        for (var row : data.path("rows")) {
            placed += row.path("placed").asInt();
            cancelled += row.path("cancelled").asInt();
        }
        assertEquals(2, placed);
        assertEquals(1, cancelled);
    }

    private void order(long id, String status) {
        db.update(
            """
                INSERT INTO ride_orders(id,passenger_id,driver_id,city,origin_name,destination_name,distance_km,amount,status)
                VALUES(?,?,?,'西安','钟楼','南门',2,10,?)
                """,
            id, rider.id(), driver.id(), status);
    }

    @Test
    void supportTicketsArePrivateAndOnlyAnAdministratorCanCloseThem() throws Exception {
        order(89412, "PAID");
        String url = "/api/tang/tickets";
        var question = Map.of("orderId", "89412", "text", "请帮我核对账单");
        call(other, post(url), question, 404);
        var id = call(rider, post(url), question, 200).get("id").asLong();
        String thread = url + "/" + id;
        assertEquals(0, call(driver, get(url), null, 200).size());
        call(driver, get(thread), null, 404);
        call(other, post(thread), Map.of("text", "越权"), 404);
        call(rider, post(thread), Map.of("text", "已解决", "close", true), 403);
        call(admin, post(thread), Map.of("text", "已核对", "close", true), 200);
        var result = call(rider, get(thread), null, 200);
        assertEquals("CLOSED", result.get("state").asText());
        assertEquals(2, result.get("messages").size());
        call(rider, post(thread), Map.of("rating", 5), 200);
        call(rider, post(thread), Map.of("rating", 4), 409);
        assertEquals(5, call(admin, get(thread), null, 200).get("rating").asInt());
        call(rider, post(url), Map.of("orderId", "", "text", "咨询车型"), 200);
    }

    @Test
    void missingLoginReturnsUnauthorizedBeforeLookingUpPersonalOrAdminData() throws Exception {
        for (String path : List.of("/api/operations", "/api/inbox", "/api/places", "/api/guides", "/api/journeys/1",
            "/api/orders/1/meter", "/api/tang/tickets")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        }
    }

    @Test
    void pollingDoesNotRefreshIdleSessionsOrReviveLoggedOutSessions() throws Exception {
        var clock = org.mockito.Mockito.mock(java.time.Clock.class);
        var now = java.time.Instant.parse("2026-11-03T10:00:00Z");
        org.mockito.Mockito.when(clock.instant()).thenReturn(now);
        var isolated =
            new AuthService(db, "admin", "", presenceProvider, inboxProvider, clock, java.time.Duration.ofMinutes(30));
        String silent = "Bearer " + isolated.login(rider.username(), password).get("token");
        String active = "Bearer " + isolated.login(rider.username(), password).get("token");
        org.mockito.Mockito.when(clock.instant()).thenReturn(now.plusSeconds(1799));
        assertEquals(rider.id(), isolated.user(silent).id());
        isolated.activity(active);
        org.mockito.Mockito.when(clock.instant()).thenReturn(now.plusSeconds(1800));
        assertThrows(ApiError.Failure.class, () -> isolated.activity(silent));
        isolated.removeExpired();
        assertEquals(rider.id(), isolated.user(active).id());
        isolated.logout(active);
        assertThrows(ApiError.Failure.class, () -> isolated.activity(active));
        call(rider, post("/api/auth/activity"), null, 200);
    }

    @Test
    void onlyAcceptedTripLocationsKeepTheReportingDriverSessionAlive() {
        var clock = org.mockito.Mockito.mock(java.time.Clock.class);
        var now = java.time.Instant.parse("2026-11-03T10:00:00Z");
        org.mockito.Mockito.when(clock.instant()).thenReturn(now);
        var isolated =
            new AuthService(db, "admin", "", presenceProvider, inboxProvider, clock, java.time.Duration.ofMinutes(30));
        String expired = "Bearer " + isolated.login(driver.username(), password).get("token");
        String active = "Bearer " + isolated.login(driver.username(), password).get("token");
        var service = org.mockito.Mockito.mock(LocationService.class);
        var context = new AuthContext(Long.toString(driver.id()), "DRIVER", "driver");
        var controller = new LocationController(service,
            Optional.of((authorization, id) -> isolated.extendActiveSession(authorization, Long.parseLong(id))));
        var request = new Requests.UploadRequest("11", 108.9, 34.2, 10, null, 1L);
        org.mockito.Mockito.when(service.upload(org.mockito.Mockito.eq(context.userId()), org.mockito.Mockito.any()))
            .thenReturn(new LocationService.UploadResult(false, "STALE", 0),
                new LocationService.UploadResult(true, null, 1, false),
                new LocationService.UploadResult(true, null, 2, true));
        org.mockito.Mockito.when(clock.instant()).thenReturn(now.plusSeconds(1799));
        controller.upload(context, expired, request);
        controller.upload(context, expired, request);
        controller.upload(context, active, request);
        org.mockito.Mockito.when(clock.instant()).thenReturn(now.plusSeconds(1800));
        db.update("UPDATE ride_users SET online=TRUE WHERE id=?", driver.id());
        assertThrows(ApiError.Failure.class, () -> isolated.user(expired));
        isolated.logout(expired);
        assertTrue(isolated.user(active).online());
        org.mockito.Mockito.when(clock.instant()).thenReturn(now.plusSeconds(3599));
        assertFalse(isolated.extendActiveSession(active, driver.id()));
    }

    @Test
    void monitorIsAdminOnlyAndSensitiveResponsesDoNotGetCached() throws Exception {
        call(rider, get("/api/operations/health"), null, 403);
        var health = call(admin, get("/api/operations/health"), null, 200);
        assertTrue(health.path("api").path("denied").asLong() > 0);
        assertEquals(300, health.path("api").path("seconds").asInt());
        mvc.perform(get("/api/auth/me").header("Authorization", tokens.get(rider.id()))
            .header("X-Request-Id", "untrusted").header("X-Trace-Id", "untrusted")).andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(header().string("X-Request-Id", org.hamcrest.Matchers.matchesPattern("[A-Z0-9]{26}")))
            .andExpect(header().string("X-Trace-Id", org.hamcrest.Matchers.matchesPattern("[a-f0-9]{32}")));
        mvc.perform(post("/api/push").contentType("application/json").content("{}")).andExpect(status().isForbidden());
    }

    @Test
    void runtimeAlertsAreDeduplicatedAndExpireAfterFiveMinutes() throws Exception {
        var meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        var clock = org.mockito.Mockito.mock(java.time.Clock.class);
        var now = java.time.Instant.parse("2026-11-03T10:00:00Z");
        org.mockito.Mockito.when(clock.instant()).thenReturn(now);
        var monitor = new ApiMonitor(clock, meters);
        var redis = new com.rh.common.cache.RedisGate(meters, java.time.Duration.ofSeconds(5));
        var health = new RuntimeHealth(monitor, redis, auth, inbox, false);
        for (int i = 0; i < 3; i++) {
            monitor.record("finance", 503, 3100000000L, "TEST" + i);
        }
        assertEquals(3, monitor.snapshot().slow());
        assertEquals(3100, monitor.snapshot().meanMs());
        health.check();
        health.check();
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM ride_messages WHERE recipient=? AND topic='运行告警'",
            Integer.class, admin.id()));
        org.mockito.Mockito.when(clock.instant()).thenReturn(now.plusSeconds(300));
        health.check();
        assertEquals(0, monitor.snapshot().requests());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM ride_messages WHERE recipient=? AND topic='运行恢复'",
            Integer.class, admin.id()));
        meters.close();
    }

    @Test
    void indexMigrationCanRunAgainOnExistingSchema() throws Exception {
        indexes.run(null);
        assertEquals(1, db.queryForObject(
            "SELECT COUNT(*) FROM information_schema.indexes WHERE LOWER(index_name)='ix_income_day'", Integer.class));
    }

    @Test
    void cityLifecycleUsesOnlyRoutableAreasWithSupportedVehicles() throws Exception {
        var draft =
            Map.of("code", "TESTCD", "name", "成都", "enabled", false, "lng", 104.06, "lat", 30.67, "radius", 50000);
        var enable = new HashMap<String, Object>(draft);
        enable.put("enabled", true);
        call(rider, post("/api/pricing/cities"), draft, 403);
        call(admin, post("/api/pricing/cities"), enable, 409);
        call(admin, post("/api/pricing/cities"), draft, 200);
        assertFalse(areas.one("TESTCD").open());
        var rule = new HashMap<String, Object>(Map.of("cityCode", "TESTCD", "vehicleType", "LUXURY", "baseAmount", 10,
            "includedKm", 2, "perKm", 2, "perMinute", 0.5));
        call(admin, post("/api/pricing/rules"), rule, 400);
        rule.put("vehicleType", "STANDARD");
        var preview =
            call(admin, post("/api/pricing/preview"), Map.of("rule", rule, "minutes", 10, "distanceKm", 4), 200);
        assertEquals(19, preview.path("total").asInt());
        assertTrue(fares.rules("TESTCD").isEmpty());
        call(admin, post("/api/pricing/rules"), rule, 200);
        call(admin, post("/api/pricing/cities"), enable, 200);
        assertTrue(areas.one("TESTCD").open());
        assertEquals(List.of("STANDARD"), areas.one("TESTCD").carTypes());
        call(rider, post("/api/pricing/quotes"), Map.of(), 410);
        call(driver, post("/api/pricing/orders/1/settle-and-request"), Map.of(), 410);
        enable.put("enabled", false);
        enable.put("archived", true);
        call(admin, post("/api/pricing/cities"), enable, 200);
        assertTrue(areas.one("TESTCD").archived());
    }

    private static Map<String, Object> tariff(String type, int base, boolean enabled) {
        return Map.of("vehicleType", type, "baseAmount", base, "includedKm", 3, "perKm", 2, "perMinute", 0.4, "enabled",
            enabled);
    }

    @Test
    void independentServicesKeepHistoryAndExposeOnlyActiveTypes() throws Exception {
        var setup = Map.of("code", "MULTI", "name", "三档测试城", "enabled", true, "lng", 108.94, "lat", 34.34, "radius",
            50000, "rules",
            List.of(tariff("PREMIUM", 22, false), tariff("ECONOMY", 8, true), tariff("STANDARD", 12, true)));
        call(rider, post("/api/pricing/cities/setup"), setup, 403);
        var city = call(admin, post("/api/pricing/cities/setup"), setup, 200);
        assertEquals("[\"ECONOMY\",\"STANDARD\"]", city.path("carTypes").toString());
        var view = call(admin, get("/api/pricing/cities"), null, 200);
        var row = java.util.stream.StreamSupport.stream(view.spliterator(), false)
            .filter(x -> "MULTI".equals(x.path("code").asText())).findFirst().orElseThrow();
        assertEquals(3, row.path("services").size());
        assertEquals(22, row.at("/services/2/baseAmount").asInt());
        assertFalse(row.at("/services/2/enabled").asBoolean(true));
        var path = "/api/pricing/rules?cityCode=MULTI";
        assertEquals(2, call(rider, get(path), null, 200).size());
        var open = Map.of("cityCode", "MULTI", "vehicleType", "PREMIUM", "enabled", true);
        call(driver, put("/api/pricing/services"), open, 403);
        call(admin, put("/api/pricing/services"), open, 200);
        call(admin, put("/api/pricing/services"), open, 200);
        assertEquals(3, call(rider, get(path), null, 200).size());
        var modified = new HashMap<>(tariff("PREMIUM", 25, false));
        modified.put("cityCode", "MULTI");
        call(admin, post("/api/pricing/rules"), modified, 200);
        modified.remove("enabled");
        call(admin, post("/api/pricing/rules"), modified, 200);
        assertEquals(5, call(admin, get(path), null, 200).size());
        assertEquals(2, call(rider, get(path), null, 200).size());
        assertEquals(List.of("ECONOMY", "STANDARD"), areas.one("MULTI").carTypes());
        call(admin, post("/api/pricing/cities/setup"), setup, 409);
        assertEquals(5, fares.rules("MULTI").size());
    }

    @Test
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void invalidServiceRollsBackTheEntireSetup() throws Exception {
        for (var types : List.of(List.of(tariff("STANDARD", 10, true), tariff("STANDARD", 20, false)),
            List.of(tariff("STANDARD", 10, true), tariff("UNKNOWN", 20, true)), List.of(tariff("ECONOMY", 0, true)))) {
            var input = Map.of("code", "BADSETUP", "name", "无效城市", "enabled", true, "lng", 108.94, "lat", 34.34,
                "rules", types);
            call(admin, post("/api/pricing/cities/setup"), input, 400);
            assertTrue(areas.find("BADSETUP").isEmpty());
            assertTrue(fares.rules("BADSETUP").isEmpty());
        }
        call(admin, post("/api/pricing/cities/setup"), Map.of("code", "NOOPEN", "name", "未开通", "enabled", true, "lng",
            108.94, "lat", 34.34, "rules", List.of(tariff("ECONOMY", 8, false))), 409);
        assertTrue(areas.find("NOOPEN").isEmpty());
    }

    @Test
    void publishedGuidesAndPrivateSavedPlaces() throws Exception {
        assertFalse(call(rider, get("/api/guides?category=司机&faq=true"), null, 200).path("items").isEmpty());
        var doc =
            new HashMap<String, Object>(Map.of("category", "乘车", "faq", true, "title", "测试起点", "content", "点击上车点"));
        call(rider, post("/api/guides"), doc, 403);
        call(admin, post("/api/guides"), doc, 200);
        assertTrue(call(rider, get("/api/guides?q=测试起点"), null, 200).path("items").isEmpty());
        var draft = call(admin, get("/api/guides?q=测试起点"), null, 200).path("items").get(0);
        doc.put("id", draft.get("id").asLong());
        doc.put("revision", 1);
        doc.put("published", true);
        call(admin, post("/api/guides"), doc, 200);
        call(admin, post("/api/guides"), doc, 409);
        assertEquals(1, call(rider, get("/api/guides?q=测试起点&faq=true"), null, 200).path("items").size());
        call(admin, delete("/api/guides/" + doc.get("id") + "?revision=2"), null, 409);
        doc.put("revision", 2);
        doc.put("published", false);
        call(admin, post("/api/guides"), doc, 200);
        call(admin, delete("/api/guides/" + doc.get("id") + "?revision=3"), null, 200);
        var place = Map.of("city", "XIAN", "label", "家", "address", "南门", "lng", 108.94, "lat", 34.25);
        call(rider, post("/api/places"), place, 200);
        call(rider, post("/api/places"), place, 200);
        var places = call(rider, get("/api/places"), null, 200);
        assertEquals(1, places.size());
        assertTrue(call(other, get("/api/places"), null, 200).isEmpty());
        var path = "/api/places/" + places.get(0).get("id").asLong();
        call(other, delete(path), null, 404);
        call(rider, delete(path), null, 200);
    }

    @Test
    void guidePaginationPreservesPublishedItemsAndDraftCategoryVisibility() throws Exception {
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        var publishedCategory = "guide-public-" + suffix;
        var draftCategory = "guide-draft-" + suffix;
        for (int i = 0; i < 11; i++) {
            call(admin, post("/api/guides"), Map.of("category", publishedCategory, "title", "Paging guide " + i,
                "content", "Published paging content", "published", true, "faq", false), 200);
        }
        call(admin, post("/api/guides"), Map.of("category", draftCategory, "title", "Private draft", "content",
            "Draft content", "published", false, "faq", false), 200);

        var first = call(rider, get("/api/guides").param("category", publishedCategory).param("page", "0"), null, 200);
        var second = call(rider, get("/api/guides").param("category", publishedCategory).param("page", "1"), null, 200);
        assertEquals(10, first.path("items").size());
        assertTrue(first.path("more").asBoolean());
        assertEquals(1, second.path("items").size());
        assertFalse(second.path("more").asBoolean());
        var ids = new HashSet<Long>();
        for (var page : List.of(first, second)) {
            assertEquals(4, page.size());
            assertEquals(11, page.path("total").asInt());
            assertTrue(page.path("items").isArray());
            assertTrue(page.path("categories").isArray());
            assertTrue(page.path("more").isBoolean());
            for (var item : page.path("items")) {
                assertTrue(ids.add(item.path("id").asLong()));
                assertEquals(publishedCategory, item.path("category").asText());
                assertTrue(item.path("published").asBoolean());
                assertEquals(1, item.path("revision").asInt());
                assertTrue(item.path("updated_at").isTextual());
                assertFalse(item.path("updated_at").asText().isBlank());
            }
        }
        assertEquals(11, ids.size());
        assertEquals(first.path("categories"), second.path("categories"));
        var publishedCategories = new HashSet<String>();
        first.path("categories").forEach(value -> publishedCategories.add(value.asText()));
        assertTrue(publishedCategories.contains(publishedCategory));
        assertFalse(publishedCategories.contains(draftCategory));

        var hidden = call(rider, get("/api/guides").param("category", draftCategory), null, 200);
        assertTrue(hidden.path("items").isEmpty());
        assertFalse(hidden.path("more").asBoolean());
        assertEquals(first.path("categories"), hidden.path("categories"));
        var visible = call(admin, get("/api/guides").param("category", draftCategory), null, 200);
        assertEquals(1, visible.path("items").size());
        assertEquals(draftCategory, visible.path("items").get(0).path("category").asText());
        assertFalse(visible.path("items").get(0).path("published").asBoolean());
        assertFalse(visible.path("more").asBoolean());
        var allCategories = new HashSet<String>();
        visible.path("categories").forEach(value -> allCategories.add(value.asText()));
        assertTrue(allCategories.contains(publishedCategory));
        assertTrue(allCategories.contains(draftCategory));
    }

    @Test
    void guideQueriesRejectNegativePagesAndOversizedSearches() throws Exception {
        for (var actor : List.of(rider, admin)) {
            call(actor, get("/api/guides").param("page", "-1"), null, 400);
            call(actor, get("/api/guides").param("q", "q".repeat(101)), null, 400);
        }
    }

    @Test
    void chatSnapshotReviewsAndPrivateNotifications() throws Exception {
        order(21, "ACCEPTED");
        journal.record(21, driver.id(), "accept", "WAITING", null);
        var snapshot = db.queryForObject("SELECT display_name FROM ride_parties WHERE order_id=21", String.class);
        auth.updateNickname(driver, "更名之后");
        var view = call(rider, get("/api/journeys/21"), null, 200);
        assertEquals(snapshot, view.get("parties").get(0).get("display_name").asText());
        assertFalse(view.get("parties").get(0).has("phone"));
        assertFalse(view.get("events").get(0).has("actor_name"));
        call(other, get("/api/journeys/21"), null, 403);
        call(rider, post("/api/journeys/21/chat"), Map.of("content", "我在南门"), 200);
        assertEquals(1, call(driver, get("/api/journeys/21/chat"), null, 200).size());
        call(admin, get("/api/journeys/21/chat"), null, 403);
        var mail = call(driver, get("/api/inbox"), null, 200);
        var path = "/api/inbox/" + mail.get("items").get(0).get("id").asLong() + "/read";
        assertEquals(0, call(other, post(path), null, 200).get("count").asInt());
        assertEquals(1, call(driver, post(path), null, 200).get("count").asInt());
        db.update("UPDATE ride_orders SET status='PAID' WHERE id=21");
        call(driver, get("/api/journeys/21/chat"), null, 403);
        var review = Map.of("rating", 5, "comment", "顺利到达");
        call(rider, post("/api/journeys/21/review"), review, 200);
        call(rider, post("/api/journeys/21/review"), review, 409);
        call(other, post("/api/journeys/21/review"), review, 403);
        call(driver, post("/api/journeys/21/review"), review, 200);
        call(driver, post("/api/journeys/21/review"), review, 409);
        assertEquals(1, call(rider, get("/api/journeys/21"), null, 200).path("driverReviews").size());
    }

    @Test
    void pendingWorkIsIndependentOfHistoryPagination() throws Exception {
        order(1, "PAYMENT_REQUESTED");
        for (int i = 2; i <= 106; i++) {
            order(i, "PAID");
        }
        var todo = call(rider, get("/api/orders?open=true"), null, 200);
        assertEquals(1, todo.size());
        assertEquals(1, todo.get(0).get("id").asLong());
        assertEquals(6, call(rider, get("/api/orders?beforeId=7"), null, 200).size());
        call(other, get("/api/operations"), null, 403);
        db.update("UPDATE ride_orders SET updated_at=DATEADD('HOUR',-2,CURRENT_TIMESTAMP) WHERE id=1");
        assertEquals(1, call(admin, get("/api/operations"), null, 200).path("alerts").size());
        var dashboard = call(admin, get("/api/operations"), null, 200);
        assertEquals(106, dashboard.path("stats").path("total").asInt());
        assertEquals(7, dashboard.path("trend").size());
        assertEquals(dashboard.at("/stats/gross").decimalValue(), dashboard.at("/trend/6/paid").decimalValue());
        assertTrue(dashboard.at("/stats/warnings").asInt() >= dashboard.path("alerts").size());
        assertTrue(dashboard.at("/stats/busy").isNumber());
        assertEquals(1,
            call(admin, get("/api/order-history?contact=desk_rider&orderId=1"), null, 200).path("items").size());
        db.update("UPDATE ride_orders SET created_at=DATEADD('MONTH',-13,CURRENT_TIMESTAMP) WHERE id IN (1,2)");
        for (String prefix : List.of("/api/orders/", "/api/journeys/")) {
            call(rider, get(prefix + "1"), null, 200);
            call(rider, get(prefix + "2"), null, 404);
            call(admin, get(prefix + "2"), null, 200);
        }
        assertEquals(1, call(rider, get("/api/order-history?orderId=1"), null, 200).path("items").size());
        assertEquals(0, call(rider, get("/api/order-history?orderId=2"), null, 200).path("items").size());
    }

    private void unpaidBill() {
        order(31, "PAYMENT_REQUESTED");
        var rule = db.queryForObject("SELECT MIN(id) FROM fare_rules WHERE city_code='XIAN'", Long.class);
        db.update("""
            INSERT INTO fare_quotes(id,owner_id,rule_id,route_id,distance_km,duration_minutes,amount,expires_at)
            VALUES('case-q',?,?,'route',2,4,10,CURRENT_TIMESTAMP)
            """, rider.id(), rule);
        db.update("INSERT INTO fare_order_quotes(order_id,quote_id) VALUES(31,'case-q')");
        db.update("""
            INSERT INTO fare_bills(id,order_id,quote_id,rule_id,distance_km,duration_minutes,amount)
            VALUES('case-b',31,'case-q',?,2,4,10)
            """, rule);
    }

    @Test
    void disputedBillIsCorrectedOnceAndNeverOverwritesPayment() throws Exception {
        unpaidBill();
        call(rider, post("/api/journeys/31/cases"), Map.of("category", "BILL", "note", "请核对"), 200);
        var issues = call(admin, get("/api/operations"), null, 200).path("cases");
        var path = "/api/journeys/31/cases/" + issues.get(0).get("id").asLong();
        var correction = new HashMap<String, Object>(Map.of("result", "CORRECTED", "note", "复核优惠差额", "amount", 9));
        call(driver, post(path), correction, 403);
        call(admin, post(path), correction, 400);
        correction.put("password", "wrong");
        call(admin, post(path), correction, 403);
        assertEquals(new BigDecimal("10.00"), orders.detail(rider, 31).get("amount"));
        correction.put("password", password);
        call(admin, post(path), correction, 200);
        call(admin, post(path), correction, 409);
        assertEquals(new BigDecimal("9.00"), orders.detail(rider, 31).get("amount"));
        assertEquals(new BigDecimal("10.00"),
            db.queryForObject("SELECT previous_amount FROM ride_cases WHERE order_id=31", BigDecimal.class));
        db.update("UPDATE ride_orders SET status='PAID' WHERE id=31");
        journey.submit(rider, 31, "BILL", "已付复核");
        var key = db.queryForObject("SELECT id FROM ride_cases WHERE order_id=31 AND state='OPEN'", Long.class);
        call(admin, post("/api/journeys/31/cases/" + key), correction, 409);
    }

    @Test
    void secondBillCaseRequiresTheAmountSeenBeforeConfirmation() throws Exception {
        unpaidBill();
        String path = "/api/journeys/31/cases/";
        journey.submit(rider, 31, "BILL", "乘客复核费用");
        journey.submit(driver, 31, "BILL", "司机复核费用");
        String issue = "SELECT id FROM ride_cases WHERE order_id=31 AND submitter=?";
        long first = db.queryForObject(issue, Long.class, rider.id());
        long second = db.queryForObject(issue, Long.class, driver.id());
        var correction = new HashMap<String, Object>(Map.of("result", "CORRECTED", "note", "核对计费明细", "password",
            password, "expectedAmount", 10, "amount", "9.99"));
        call(admin, post(path + first), correction, 200);
        var cases = db.queryForList("SELECT * FROM ride_cases WHERE order_id=31 ORDER BY id");
        assertEquals("CORRECTED", cases.getFirst().get("state"));
        assertEquals("OPEN", cases.getLast().get("state"));
        String notifications = "SELECT COUNT(*) FROM ride_messages WHERE order_id=31";
        int sent = db.queryForObject(notifications, Integer.class);

        correction.put("amount", "9.80");
        correction.put("expectedAmount", "10.00");
        var conflict = call(admin, post(path + second), correction, 409);
        assertTrue(conflict.path("message").asText().contains("账单金额已变化"));
        assertEquals(new BigDecimal("9.99"), orders.detail(rider, 31).get("amount"));
        assertEquals(new BigDecimal("9.99"),
            db.queryForObject("SELECT amount FROM fare_bills WHERE order_id=31", BigDecimal.class));
        assertEquals(1, db.queryForObject("SELECT version FROM ride_orders WHERE id=31", Integer.class));
        assertEquals(cases, db.queryForList("SELECT * FROM ride_cases WHERE order_id=31 ORDER BY id"));
        assertEquals(sent, db.queryForObject(notifications, Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM ride_events WHERE order_id=31 AND action='case-close'",
            Integer.class));

        for (String invalid : List.of("", "-9.99", "9.991")) {
            correction.put("expectedAmount", invalid);
            call(admin, post(path + second), correction, 400);
        }
        correction.put("expectedAmount", "9.99");
        call(admin, post(path + second), correction, 200);
        assertEquals(new BigDecimal("9.80"), orders.detail(rider, 31).get("amount"));
        var resolved = db.queryForMap("SELECT * FROM ride_cases WHERE id=?", second);
        assertEquals("CORRECTED", resolved.get("state"));
        assertEquals(new BigDecimal("9.99"), resolved.get("previous_amount"));
        assertEquals(new BigDecimal("9.80"), resolved.get("revised_amount"));
        assertEquals(cases.getFirst(), db.queryForMap("SELECT * FROM ride_cases WHERE id=?", first));
    }

    @Test
    void incidentClosureIsRoleAndVersionProtected() throws Exception {
        order(41, "IN_PROGRESS");
        journey.submit(driver, 41, "INCIDENT", "车辆故障");
        var data = Map.of("reason", "双方已确认提前送达", "version", 0);
        call(driver, post("/api/journeys/41/interrupt"), data, 403);
        call(admin, post("/api/journeys/41/interrupt"), Map.of("version", 1, "reason", "重复确认"), 409);
        call(admin, post("/api/journeys/41/interrupt"), data, 200);
        var info = call(admin, get("/api/journeys/41"), null, 200);
        assertEquals("FINISHED", info.path("order").path("status").asText());
        assertTrue(info.path("events").toString().contains("双方已确认提前送达"));
    }
}
