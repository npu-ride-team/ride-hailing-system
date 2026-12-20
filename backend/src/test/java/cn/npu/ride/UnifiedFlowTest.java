package cn.npu.ride;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 收敛后的关键回归：真实登录 → C 工作状态 → 真实订单 → 真实派单 → 接单 → 行程。
 *
 * <p>不使用 contract-mock，也不手工改库；所有事实都通过统一 HTTP 入口产生。</p>
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:unified_flow_test;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
        "spring.data.redis.host=127.0.0.1", "spring.data.redis.port=1"
})
@AutoConfigureMockMvc
class UnifiedFlowTest extends CachedRouteTestSupport {
    @Autowired DriverEligibilityService eligibility;

    @Autowired
    MockMvc http;
    @Autowired
    ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired OrderService orders;

    @Test
    void realOrderFlowsThroughDispatchAndTripActions() throws Exception {
        String user = "unified_driver_" + System.nanoTime();
        http.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"test-password-123","role":"DRIVER"}
                                """.formatted(user)))
                .andExpect(status().isOk());

        JsonNode login = body(http.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"test-password-123"}
                                """.formatted(user)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        String token = login.path("token").asText();
        String driverId = login.path("user").path("id").asText();
        String bearer = "Bearer " + token;
        var ordinary = auth.register("demo_p_" + driverId, "test-password-123", "PASSENGER");
        http.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"username":"@demo-p:%s","password":"test-password-123","role":"PASSENGER"}
                        """.formatted(driverId))).andExpect(status().isBadRequest());

        eligibility.approveAndBind(Long.parseLong(driverId), "陕A10201", "ECONOMY");
        http.perform(put("/api/city/setting").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cityCodes":["XIAN"],"expectedVersion":0}
                                """))
                .andExpect(status().isOk());
        http.perform(post("/api/point/upload").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"lng":108.940174,"lat":34.341568,"accuracyM":20,"seq":1}
                                """))
                .andExpect(status().isOk());

        JsonNode work = body(http.perform(put("/api/driver-user-work-status").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"workStatus":"ONLINE","expectedVersion":1}
                                """))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("ONLINE", work.path("data").path("workStatus").asText());

        String passenger = "Bearer " + auth.login(ordinary.username(), "test-password-123").get("token");
        JsonNode created = bookTrip(passenger);
        String orderId = created.get("orderId").asText();
        assertEquals("PUSHED", created.get("dispatchStatus").asText());
        assertEquals(ordinary.id(), ((Number) orders.detail(ordinary, Long.parseLong(orderId)).get("passenger_id")).longValue());
        var offered = body(http.perform(get("/api/dispatch/tasks/current").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(orderId, offered.at("/data/orderId").asText());

        JsonNode detail = body(http.perform(get("/api/order/" + orderId).header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(1, detail.path("data").path("status").asInt());

        int version = detail.path("data").path("version").asInt();
        for (String action : new String[]{"ACCEPT", "DEPART_PICKUP", "ARRIVE_PICKUP", "BOARD",
                "ARRIVE_DEST"}) {
            if (action.equals("ARRIVE_DEST")) {
                http.perform(post("/api/point/upload").header("Authorization", bearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("""
                                        {"orderId":"%s","lng":108.948874,"lat":34.351068,"seq":2}
                                        """.formatted(orderId))).andExpect(status().isOk());
            }
            JsonNode result = body(http.perform(put("/api/order").header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"orderId":"%s","action":"%s","expectedVersion":%d}
                                    """.formatted(orderId, action, version)))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            version = result.path("data").path("version").asInt();
        }

        JsonNode finalOrder = body(http.perform(get("/api/order/" + orderId).header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(6, finalOrder.path("data").path("status").asInt());
        payOrder(passenger, orderId, 409);
        http.perform(post("/api/pricing/orders/" + orderId + "/settle-and-request")
                .header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"distanceKm":7,"durationMinutes":12}
                        """)).andExpect(status().isOk());
        // 司机不能代付，旧命名格式的普通账号也只能由本人付款。
        payOrder(bearer, orderId, 403);
        assertEquals("PAYMENT_REQUESTED", orders.detail(ordinary, Long.parseLong(orderId)).get("status"));
        String firstPayment = payOrder(passenger, orderId, 200).get("id").asText();
        assertFalse(firstPayment.isBlank());
        assertEquals(firstPayment, payOrder(passenger, orderId, 200).get("id").asText());
        var driver = auth.find(Long.parseLong(driverId));
        assertEquals("PAID", orders.detail(driver, Long.parseLong(orderId)).get("status"));
    }

    private JsonNode body(String raw) throws Exception {
        return json.readTree(raw);
    }
}
