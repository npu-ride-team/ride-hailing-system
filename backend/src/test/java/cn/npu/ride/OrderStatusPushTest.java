package cn.npu.ride;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:order_status_push;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.data.redis.port=1", "rh.dispatch.timeout-scan-interval-ms=3600000"})
@AutoConfigureMockMvc
class OrderStatusPushTest extends CachedRouteTestSupport {
    @Autowired
    MockMvc http;
    @Autowired
    ObjectMapper json;
    @Autowired
    AuthService auth;
    @Autowired
    DriverEligibilityService eligibility;
    @Autowired
    DispatchTaskRepository tasks;
    @Autowired
    JdbcTemplate db;
    @Autowired
    OrderService orders;
    @Autowired
    TransactionTemplate transaction;
    private String passenger, driver, id;
    private int initialVersion;

    @Test
    void driverCanCancelAcceptedOrderOnceAndRollbackDoesNotNotifyOrRelease() throws Exception {
        book("accepted", 108.94);
        action("ACCEPT", initialVersion, 200);
        assertStatus(initialVersion + 1, 2);
        transaction.executeWithoutResult(tx -> {
            orders.cancel(auth.user(driver), Long.parseLong(id), initialVersion + 1, "");
            assertEquals(2, statusCount());
            tx.setRollbackOnly();
        });
        assertEquals(1, statusCount());
        assertEquals("BUSY", work());
        action("CANCEL", initialVersion, 409);
        assertEquals(1, statusCount());
        assertEquals(9, action("CANCEL", initialVersion + 1, 200).at("/data/status").asInt());
        assertStatus(initialVersion + 2, 9);
        assertEquals("ONLINE", work());
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        action("CANCEL", initialVersion + 2, 200);
        assertEquals(2, statusCount());
        assertEquals("DRIVER",
            db.queryForObject("SELECT actor_role FROM ride_cancellation WHERE order_id=?", String.class, id));
    }

    @Test
    void pendingCancellationAlsoNotifiesOfferedDriver() throws Exception {
        book("waiting", 108.69);
        call(passenger, post("/api/order/" + id + "/cancel"), Map.of("expectedVersion", initialVersion), 200);
        assertStatus(initialVersion + 1, 9);
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        assertEquals(1, statusCount());
    }

    @Test
    void noReasonShortcutCannotBypassDepartureRules() throws Exception {
        book("depart", 109.18);
        action("ACCEPT", initialVersion, 200);
        action("DEPART_PICKUP", initialVersion + 1, 200);
        assertStatus(initialVersion + 2, 3);
        action("CANCEL", initialVersion + 2, 400);
        assertEquals(2, statusCount());
        assertEquals("BUSY", work());
        call(driver, post("/api/order/" + id + "/cancel"),
            Map.of("expectedVersion", initialVersion + 2, "reason", "车辆故障"), 200);
        assertStatus(initialVersion + 3, 9);
        assertEquals(3, statusCount());
        assertEquals("ONLINE", work());
    }

    private void assertStatus(int version, int expected) throws Exception {
        String body = db.queryForObject("""
            SELECT payload FROM t_event_outbox
            WHERE event_type='ORDER_STATUS' AND aggregate_id=? AND aggregate_version=?
            """, String.class, "order:" + id, version);
        var event = json.readTree(body);
        assertEquals(id, event.at("/payload/orderId").asText());
        assertEquals(expected, event.at("/payload/status").asInt());
        assertEquals(version, event.at("/payload/version").asInt());
        assertEquals(version, event.path("bizVersion").asInt());
        assertEquals(2, event.path("targets").size());
        assertEquals("PASSENGER", event.at("/targets/0/role").asText());
        assertEquals(auth.user(passenger).id(), event.at("/targets/0/userId").asLong());
        assertEquals("DRIVER", event.at("/targets/1/role").asText());
        assertEquals(auth.user(driver).id(), event.at("/targets/1/userId").asLong());
    }

    private int statusCount() {
        return db.queryForObject(
            "SELECT COUNT(*) FROM t_event_outbox WHERE event_type='ORDER_STATUS' AND aggregate_id=?", Integer.class,
            "order:" + id);
    }

    private String work() throws Exception {
        return call(driver, get("/api/work-status"), null, 200).at("/data/workStatus").asText();
    }

    private JsonNode action(String name, int version, int status) throws Exception {
        return call(driver, put("/api/order"), Map.of("orderId", id, "action", name, "expectedVersion", version),
            status);
    }

    private void book(String suffix, double lng) throws Exception {
        passenger = register("pax_" + suffix, "PASSENGER");
        driver = register("driver_" + suffix, "DRIVER");
        long driverId = auth.user(driver).id();
        IdentityFixture.submit(db, driverId, "陕A" + String.format("%05d", driverId), "ECONOMY");
        eligibility.approveAndBind(driverId, "陕A" + String.format("%05d", driverId), "ECONOMY");
        call(driver, put("/api/city/setting"), Map.of("cityCodes", new String[] {"XIAN"}, "expectedVersion", 0), 200);
        call(driver, post("/api/point/upload"), Map.of("lng", lng, "lat", 34.34, "seq", 1), 200);
        call(driver, put("/api/driver-user-work-status"), Map.of("workStatus", "ONLINE", "expectedVersion", 1), 200);
        var order = placeOrder(passenger, "XIAN", lng, 34.34);
        id = order.get("orderId").asText();
        initialVersion = order.get("version").asInt();
        assertEquals(Long.toString(driverId), tasks.findActiveByOrderId(id).orElseThrow().driverId());
    }

    private String register(String name, String role) {
        String password = "Test-status-731!";
        auth.register(name, password, role);
        return "Bearer " + auth.login(name, password).get("token");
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
