package cn.npu.ride;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.time.Times;
import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.service.DispatchTimeoutJob;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:waiting_match;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.port=1", "rh.dispatch.timeout-scan-interval-ms=3600000"
})
@AutoConfigureMockMvc
class WaitingOrderMatcherTest extends CachedRouteTestSupport {
    private static final double LNG = 108.94, LAT = 34.34;
    @Autowired AuthService auth;
    @Autowired MockMvc http;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired DriverEligibilityService eligibility;
    @Autowired DispatchTaskRepository tasks;
    @Autowired DispatchTimeoutJob timeouts;
    @Autowired PricingService pricing;

    @Test
    void rejectsCoarseFixIncludingOldRowsAndMatchesOnlyAfterAccurateUpload() throws Exception {
        String city = city("FIX");
        String pax = register("fix_passenger", "PASSENGER");
        String id = book(pax, city);
        String driver = driver("fix_driver", city, "ECONOMY");
        String uid = uid(driver);
        upload(driver, 1, 20, true);
        db.update("UPDATE t_driver_location SET accuracy_m=9000 WHERE driver_id=?", uid);
        online(driver);
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        assertEquals("NO_DRIVER", call(pax, post("/api/orders/" + id + "/redispatch"), null, 200)
                .path("dispatchStatus").asText());
        upload(driver, 2, -1, false);
        upload(driver, 2, 201, false);
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM t_driver_location WHERE driver_id=?", Integer.class, uid));
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        upload(driver, 2, 200, true);
        assertEquals(uid, active(id).driverId());
        long version = accept(driver, id);
        for (String action : new String[]{"DEPART_PICKUP", "ARRIVE_PICKUP"}) {
            version = act(driver, id, version, action, 200);
        }
        call(driver, post("/api/point/upload"),
                Map.of("lng", LNG, "lat", LAT, "orderId", id, "seq", 3, "accuracyM", 10), 200);
        db.update("UPDATE t_driver_location SET accuracy_m=-5 WHERE order_id=?", id);
        assertEquals(0, call(pax, get("/api/point/track/" + id), null, 200).at("/data/totalPoints").asInt(-1));
        act(driver, id, version, "BOARD", 422);
    }

    @Test
    void onlineAfterFixMatchesWaitingOrderButDoesNotRepeatRejectedOrExpiredOffers() throws Exception {
        String city = city("RETRY");
        String id = book(register("retry_passenger", "PASSENGER"), city);
        String first = driver("retry_one", city, "ECONOMY");
        upload(first, 1, 30, true);
        online(first);
        var task = active(id);
        assertEquals(uid(first), task.driverId());
        call(first, post("/api/dispatch/tasks/" + task.attemptId() + "/reject"), null, 200);
        upload(first, 2, 20, true);
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());

        String second = driver("retry_two", city, "ECONOMY");
        online(second);
        upload(second, 1, 15, true);
        assertEquals(uid(second), active(id).driverId());
        db.update("UPDATE t_dispatch_task SET expires_at=? WHERE attempt_id=?",
                Times.toDb(Instant.now().minusSeconds(1)), active(id).attemptId());
        timeouts.expireOverdueTasks();
        upload(second, 2, 15, true);
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        assertEquals(2, tasks.triedDrivers(id).size());
    }

    @Test
    void onlyQualifiedIdleDriverInRightCityAndVehicleReceivesOffer() throws Exception {
        String city = city("LOCAL");
        String otherCity = city("NORTH");
        String pax = register("local_passenger", "PASSENGER");
        String driver = driver("local_driver", city, "ECONOMY");
        online(driver);
        String elsewhere = book(register("other_passenger", "PASSENGER"), otherCity);
        upload(driver, 1, 10, true);
        assertTrue(tasks.findActiveByOrderId(elsewhere).isEmpty());
        call(driver, post("/api/point/upload"), Map.of("lng", 109.4, "lat", LAT, "seq", 2), 200);
        String id = book(pax, city);
        String wrong = driver("other_vehicle", city, "PREMIUM");
        online(wrong);
        upload(wrong, 1, 10, true);
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        upload(driver, 3, 10, true);
        assertEquals(uid(driver), active(id).driverId());
        assertTrue(tasks.findActiveByOrderId(elsewhere).isEmpty());
        assertEquals("WAITING", db.queryForObject("SELECT status FROM ride_orders WHERE id=?", String.class, id));
        upload(driver, 4, 10, true);
        assertEquals(1, tasks.triedDrivers(id).size());
        accept(driver, id);
        String next = book(register("another_pax", "PASSENGER"), city);
        upload(driver, 5, 10, true);
        assertTrue(tasks.findActiveByOrderId(next).isEmpty());
    }

    @Test
    void concurrentFixesProduceOneOfferAndOneNotification() throws Exception {
        String city = city("RACE");
        String id = book(register("race_pax", "PASSENGER"), city);
        String a = driver("race_first", city, "ECONOMY");
        String b = driver("race_second", city, "ECONOMY");
        online(a);
        online(b);
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> { start.await(); upload(a, 1, 10, true); return true; });
            var two = pool.submit(() -> { start.await(); upload(b, 1, 10, true); return true; });
            start.countDown();
            assertTrue(one.get(15, TimeUnit.SECONDS));
            assertTrue(two.get(15, TimeUnit.SECONDS));
        }
        assertNotNull(active(id));
        assertEquals(1, tasks.triedDrivers(id).size());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM t_event_outbox WHERE event_type='ORDER_PUSH' AND aggregate_id=?",
                Integer.class, "order:" + id));
    }

    private DispatchTask active(String order) {
        return tasks.findActiveByOrderId(order).orElseThrow();
    }

    private long accept(String driver, String id) throws Exception {
        var order = call(driver, get("/api/order/" + id), null, 200).path("data");
        return act(driver, id, order.path("version").asLong(), "ACCEPT", 200);
    }

    private long act(String driver, String id, long version, String action, int code) throws Exception {
        return call(driver, put("/api/order"), Map.of("orderId", id, "action", action, "expectedVersion", version), code)
                .at("/data/version").asLong();
    }

    private String city(String city) {
        pricing.city(city, "西安测试" + city, true);
        pricing.rule(city, "ECONOMY", BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);
        return city;
    }

    private String book(String token, String city) throws Exception {
        var order = placeOrder(token, city, LNG, LAT);
        assertEquals("FAILED", order.path("dispatchStatus").asText());
        return order.get("orderId").asText();
    }

    private String driver(String username, String city, String vehicle) throws Exception {
        String token = register(username, "DRIVER");
        long id = auth.user(token).id();
        eligibility.approveAndBind(id, "陕A" + String.format("%05d", id), vehicle);
        call(token, put("/api/city/setting"), Map.of("cityCodes", new String[]{city}, "expectedVersion", 0), 200);
        return token;
    }

    private void online(String token) throws Exception {
        call(token, put("/api/driver-user-work-status"), Map.of("workStatus", "ONLINE", "expectedVersion", 1), 200);
    }

    private void upload(String driver, long seq, int accuracy, boolean expected) throws Exception {
        var data = call(driver, post("/api/point/upload"),
                Map.of("lng", LNG, "lat", LAT, "seq", seq, "accuracyM", accuracy), 200).path("data");
        assertEquals(expected, data.get("accepted").asBoolean());
        if (!expected) assertEquals("INACCURATE", data.path("reason").asText());
    }

    private String uid(String token) {
        return Long.toString(auth.user(token).id());
    }

    private String register(String name, String role) {
        String password = "Test-match-742!";
        auth.register(name, password, role);
        return "Bearer " + auth.login(name, password).get("token");
    }

    private JsonNode call(String token, MockHttpServletRequestBuilder request, Object body, int expected) throws Exception {
        if (token != null) request.header("Authorization", token);
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        var response = http.perform(request).andExpect(status().is(expected)).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray());
    }
}
