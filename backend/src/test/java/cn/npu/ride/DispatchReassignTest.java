package cn.npu.ride;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.time.Times;
import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.model.TaskStatus;
import com.rh.dispatch.domain.service.DispatchTimeoutJob;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 用真实报价单验证 IF-07/09，不依赖演示造单、外部 Redis 或共享库。 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:dispatch_reassign;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
    "spring.data.redis.port=1", "rh.dispatch.timeout-scan-interval-ms=3600000", "rh.dispatch.track-max-points=2"})
@AutoConfigureMockMvc
class DispatchReassignTest extends CachedRouteTestSupport {
    private static final String PASSWORD = "Test-radius-731!";
    private static final double LAT = 34.341568;
    @Autowired
    AuthService auth;
    @Autowired
    MockMvc http;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate db;
    @Autowired
    DispatchTaskRepository tasks;
    @Autowired
    DispatchTimeoutJob timeouts;
    @Autowired
    PricingService pricing;
    private String admin;
    private String city = "XIAN";

    @BeforeEach
    void setUp() {
        auth.bootstrapAdmin("radius_admin", PASSWORD);
        admin = login("radius_admin");
    }

    @Test
    void offersNearestFirstRegardlessOfDistanceThenAllowsRetryWithANewDriver() throws Exception {
        double lng = 108.94;
        String passenger = passenger("radius_rider");
        // 最远司机先上线，按距离而非上线顺序或司机编号逐个邀请。
        Driver third = online("radius_far", lng + 0.21); // 约 19 km
        Driver second = online("radius_mid", lng + 0.12); // 约 11 km
        Driver first = online("radius_near", lng + 0.0435); // 约 4 km
        String id = order(passenger, lng);

        var one = active(id, first, 1);
        assertTrue(reject(first, one).path("reassigned").asBoolean());
        var two = active(id, second, 2);
        assertTrue(reject(second, two).path("reassigned").asBoolean());
        var three = active(id, third, 3);
        var result = reject(third, three);
        assertFalse(result.path("reassigned").asBoolean());
        assertTrue(result.path("closed").asBoolean());
        reject(third, three); // 网络重试不能再写一次无司机事件。
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM t_dispatch_task WHERE order_id=? AND status='REJECTED'",
            Integer.class, id));
        assertEquals(1, db.queryForObject(
            "SELECT COUNT(*) FROM ride_events WHERE order_id=? AND action='NO_DRIVER_AVAILABLE'", Integer.class, id));
        assertEquals("WAITING", db.queryForObject("SELECT status FROM ride_orders WHERE id=?", String.class, id));

        Driver fresh = online("radius_new", lng + 0.001);
        call(passenger, post("/api/orders/" + id + "/redispatch"), null, 200);
        active(id, fresh, 1);
    }

    @Test
    void timeoutUsesNextRoundEvenForDistantDriverThenCancelReleasesDriverAndKeepsAuthorizedTrack() throws Exception {
        city = "TRACK";
        pricing.city(city, "西安轨迹测试", true);
        pricing.rule(city, "ECONOMY", BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);
        double lng = 108.71;
        String passenger = passenger("track_rider");
        String other = passenger("track_other");
        Driver first = online("track_near", lng);
        Driver driver = online("track_far", lng + 0.15);
        String id = order(passenger, lng);
        var one = active(id, first, 1);
        db.update("UPDATE t_dispatch_task SET expires_at=? WHERE attempt_id=?",
            Times.toDb(Instant.now().minusSeconds(1)), one.attemptId());
        timeouts.expireOverdueTasks();
        assertEquals(TaskStatus.EXPIRED, tasks.findByAttemptId(one.attemptId()).orElseThrow().status());
        active(id, driver, 2);

        var detail = call(driver.token(), get("/api/order/" + id), null, 200).path("data");
        var accepted = call(driver.token(), put("/api/order"),
            Map.of("orderId", id, "action", "ACCEPT", "expectedVersion", detail.path("version").asLong()), 200)
            .path("data");
        assertEquals("BUSY", work(driver));
        // Match DATETIME(3) precision so rapid requests cannot round the previous fix into the future.
        Instant firstSampleAt = Instant.now().truncatedTo(ChronoUnit.MILLIS).plusMillis(1);
        for (int seq = 2; seq <= 5; seq++) {
            var location = Map.of("orderId", id, "lng", lng + seq * 0.001, "lat", LAT, "seq", seq, "collectedAt",
                firstSampleAt.plusMillis(seq - 2).toString());
            assertTrue(call(driver.token(), post("/api/point/upload"), location, 200).at("/data/accepted").asBoolean());
        }
        String track = "/api/point/track/" + id;
        var view = call(passenger, get(track), null, 200).path("data");
        assertEquals(4, view.path("totalPoints").asInt());
        assertEquals(2, view.path("points").size());
        assertEquals("108.715000", view.at("/points/1/lng").asText());
        call(other, get(track), null, 403);
        call(first.token(), get(track), null, 403);
        call(driver.token(), get(track), null, 200);
        call(admin, get(track), null, 200);

        call(passenger,
            post("/api/orders/" + id + "/cancel").param("expectedVersion", accepted.path("version").asText()), null,
            200);
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        assertEquals("ONLINE", work(driver));
        call(driver.token(), post("/api/point/upload"), Map.of("orderId", id, "lng", lng, "lat", LAT, "seq", 6), 403);
        assertEquals(view, call(passenger, get(track), null, 200).path("data"));
        timeouts.expireOverdueTasks();
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
    }

    private record Driver(String id, String token) {
    }

    private DispatchTask active(String id, Driver driver, int round) {
        var task = tasks.findActiveByOrderId(id).orElseThrow();
        assertEquals(TaskStatus.PUSHED, task.status());
        assertEquals(driver.id(), task.driverId());
        assertEquals(round, task.round());
        return task;
    }

    private JsonNode reject(Driver driver, DispatchTask task) throws Exception {
        return call(driver.token(), post("/api/dispatch/tasks/" + task.attemptId() + "/reject"), null, 200)
            .path("data");
    }

    private String work(Driver driver) throws Exception {
        return call(driver.token(), get("/api/work-status"), null, 200).at("/data/workStatus").asText();
    }

    private String order(String passenger, double lng) throws Exception {
        return placeOrder(passenger, city, lng, LAT).get("orderId").asText();
    }

    private Driver online(String name, double lng) throws Exception {
        long id = auth.register(name, PASSWORD, "DRIVER").id();
        IdentityFixture.submit(db, id, "陕D" + String.format("%05d", id), "ECONOMY", city);
        call(admin, post("/api/admin/drivers/" + id + "/approve"),
            Map.of("applicationId", DriverDocuments.legacyApplication(id), "plateNo", "陕D" + String.format("%05d", id),
                "vehicleType", "ECONOMY"),
            200);
        String token = login(name);
        call(token, put("/api/city/setting"), Map.of("cityCodes", new String[] {city}, "expectedVersion", 0), 200);
        call(token, post("/api/point/upload"), Map.of("lng", lng, "lat", LAT, "accuracyM", 20, "seq", 1), 200);
        call(token, put("/api/driver-user-work-status"), Map.of("workStatus", "ONLINE", "expectedVersion", 1), 200);
        return new Driver(Long.toString(id), token);
    }

    private String passenger(String name) {
        auth.register(name, PASSWORD, "PASSENGER");
        return login(name);
    }

    private String login(String name) {
        return "Bearer " + auth.login(name, PASSWORD).get("token");
    }

    private JsonNode call(String token, MockHttpServletRequestBuilder request, Object body, int expected)
        throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        }
        var response = http.perform(request.header("Authorization", token)).andExpect(status().is(expected)).andReturn()
            .getResponse();
        return json.readTree(response.getContentAsByteArray());
    }
}
