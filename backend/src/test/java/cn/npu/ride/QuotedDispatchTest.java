package cn.npu.ride;

import java.time.Instant;
import java.util.Map;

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
import com.rh.dispatch.domain.service.DispatchTimeoutJob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** T04、T05、T10：真实报价单在两个工作台共享资格、派单、位置、最终账单。 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:quoted_dispatch;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
    "spring.data.redis.port=1", "rh.dispatch.timeout-scan-interval-ms=3600000"})
@AutoConfigureMockMvc
class QuotedDispatchTest extends CachedRouteTestSupport {
    private static final String PASSWORD = "Test-driver-713!";
    @Autowired
    AuthService auth;
    @Autowired
    MockMvc http;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate db;
    @Autowired
    DispatchTimeoutJob timeouts;

    @Test
    void quoteRejectExpireAcceptVerifyLocationsAndSettle() throws Exception {
        auth.bootstrapAdmin("dispatch_admin", PASSWORD);
        String admin = login("dispatch_admin");
        auth.register("quoted_pax", PASSWORD, "PASSENGER");
        String pax = login("quoted_pax");
        var route = cacheRoute(108.940174, 34.341568, 108.948874, 34.351068, 5000, 600);
        var request = quoteRoute(pax, "XIAN", route);
        var order = placeOrder(pax, request);
        assertEquals("FAILED", order.get("dispatchStatus").asText());
        String id = order.get("orderId").asText();
        String retry = "/api/orders/" + id + "/redispatch";
        String first = online(admin, "driver_one", 108.940174);
        String second = online(admin, "driver_two", 108.940674);
        String driver = online(admin, "driver_three", 108.941174);
        assertEquals("PUSHED", call(pax, post(retry), null, 200).get("dispatchStatus").asText());
        var task = currentTask(first);
        assertEquals(id, task.get("orderId").asText());
        assertEquals(id, placeOrder(pax, request).get("orderId").asText());
        assertEquals(task.get("attemptId"), currentTask(first).get("attemptId"));
        String reject = "/api/dispatch/tasks/" + task.get("attemptId").asText() + "/reject";
        call(driver, post(reject), null, 403);
        assertTrue(call(first, post(reject), null, 200).at("/data/reassigned").asBoolean());
        call(first, post(reject), null, 200);
        call(first, get("/api/order/" + id), null, 403);
        call(first, put("/api/order"), Map.of("orderId", id, "action", "ACCEPT"), 403);

        var secondTask = currentTask(second);
        // 仅回拨任务截止时间，实际扫描、关闭、重派与线上走相同代码。
        db.update("UPDATE t_dispatch_task SET expires_at=? WHERE attempt_id=?",
            Times.toDb(Instant.now().minusSeconds(1)), secondTask.get("attemptId").asText());
        // 即使后台扫描尚未触发，过期候选也无权读取、承接该订单。
        call(second, get("/api/order/" + id), null, 403);
        call(second, put("/api/order"), Map.of("orderId", id, "action", "ACCEPT"), 403);
        timeouts.expireOverdueTasks();
        assertEquals(id, currentTask(driver).get("orderId").asText());
        call(pax, post(retry), null, 200);
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM t_dispatch_task WHERE order_id=?", Integer.class, id));
        var detail = call(driver, get("/api/order/" + id), null, 200).get("data");
        int version = detail.get("version").asInt();
        for (String action : new String[] {"ACCEPT", "DEPART_PICKUP", "ARRIVE_PICKUP"}) {
            version = act(driver, id, version, action, 200).at("/data/version").asInt();
            assertSameActiveOrder(pax, driver, id, version);
        }
        call(pax, post(retry), null, 409);
        var dest = Map.of("orderId", id, "seq", 2, "lng", 108.948874, "lat", 34.351068);
        call(first, post("/api/point/upload"), dest, 403);
        call(driver, post("/api/point/upload"), dest, 200);
        act(driver, id, version, "BOARD", 422);
        var pickup = Map.of("orderId", id, "seq", 3, "lng", 108.940174, "lat", 34.341568);
        call(driver, post("/api/point/upload"), pickup, 200);
        version = act(driver, id, version, "BOARD", 200).at("/data/version").asInt();
        assertSameActiveOrder(pax, driver, id, version);
        assertFalse(call(driver, post("/api/point/upload"), dest, 200).at("/data/accepted").asBoolean());
        act(driver, id, version, "ARRIVE_DEST", 422);
        call(driver, post("/api/point/upload"), Map.of("orderId", id, "seq", 4, "lng", 108.948874, "lat", 34.351068),
            200);
        assertEquals(7, act(driver, id, version, "ARRIVE_DEST", 200).at("/data/status").asInt());
        assertEquals("ONLINE", call(driver, get("/api/work-status"), null, 200).at("/data/workStatus").asText());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM fare_bills", Integer.class));
        var meter = call(pax, get("/api/orders/" + id + "/meter"), null, 200);
        assertEquals(3, meter.get("firstSeq").asLong());
        assertEquals(4, meter.get("lastSeq").asLong());
        assertEquals(2, meter.get("samples").asInt());
        assertTrue(meter.get("distanceMeters").asLong() > 1000);
        call(first, get("/api/orders/" + id + "/meter"), null, 403);
        String settlement = "/api/pricing/orders/" + id + "/settle-and-request";
        var actual = Map.of("distanceKm", 8, "durationMinutes", 15);
        call(first, post(settlement), actual, 410);
        call(driver, post(settlement), actual, 410);
        call(first, post("/api/orders/" + id + "/request-payment"), null, 403);
        call(driver, post("/api/orders/" + id + "/request-payment"), null, 409);
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM fare_bills", Integer.class));
        assertEquals(7, call(driver, get("/api/order/" + id), null, 200).at("/data/status").asInt());
        assertEquals(10, call(pax, get("/api/orders/" + id), null, 200).get("amount").asInt());
        var trace = call(admin, get("/api/admin/orders/" + id + "/trace"), null, 200);
        assertEquals(3, trace.path("attempts").size());
        assertEquals("REJECTED", trace.at("/attempts/0/status").asText());
        assertEquals("DRIVER_REJECT", trace.at("/attempts/0/reason").asText());
        assertEquals("EXPIRED", trace.at("/attempts/1/status").asText());
        assertEquals("ACCEPTED", trace.at("/attempts/2/status").asText());
        assertEquals(meter.get("distanceMeters").asLong(), trace.at("/meter/meters").asLong());
        assertEquals(2, trace.at("/meter/samples").asInt());
        assertEquals(10, trace.at("/bill/amount").asInt());
    }

    private void assertSameActiveOrder(String passenger, String driver, String id, int version) throws Exception {
        var riderView = call(passenger, get("/api/order/current"), null, 200).path("data");
        var driverView = call(driver, get("/api/order/current-order-detail"), null, 200).path("data");
        assertEquals(id, riderView.path("orderId").asText());
        assertEquals(version, riderView.path("version").asInt());
        assertEquals(riderView, driverView);
    }

    private JsonNode currentTask(String driver) throws Exception {
        return call(driver, get("/api/dispatch/tasks/current"), null, 200).get("data");
    }

    private JsonNode act(String driver, String id, int version, String action, int expected) throws Exception {
        return call(driver, put("/api/order"), Map.of("orderId", id, "action", action, "expectedVersion", version),
            expected);
    }

    private String login(String username) {
        return "Bearer " + auth.login(username, PASSWORD).get("token");
    }

    private String online(String admin, String username, double lng) throws Exception {
        long driver = auth.register(username, PASSWORD, "DRIVER").id();
        IdentityFixture.submit(db, driver, "陕D" + String.format("%05d", driver), "ECONOMY");
        call(admin, post("/api/admin/drivers/" + driver + "/approve"),
            Map.of("applicationId", DriverDocuments.legacyApplication(driver), "plateNo",
                "陕D" + String.format("%05d", driver), "vehicleType", "ECONOMY"),
            200);
        String token = login(username);
        call(token, put("/api/city/setting"), Map.of("cityCodes", new String[] {"XIAN"}, "expectedVersion", 0), 200);
        call(token, post("/api/point/upload"), Map.of("lng", lng, "lat", 34.341568, "accuracyM", 20, "seq", 1), 200);
        call(token, put("/api/driver-user-work-status"), Map.of("workStatus", "ONLINE", "expectedVersion", 1), 200);
        return token;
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
