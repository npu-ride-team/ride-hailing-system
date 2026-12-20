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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 后台支付回归：司机到达终点后立即可接新单，旧单的收款/支付在后台进行，
 * 且不占用运力、不误伤已经开始的第二单。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:background_payment_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=1"
})
@AutoConfigureMockMvc
class BackgroundPaymentTest extends CachedRouteTestSupport {
    @Autowired DriverEligibilityService eligibility;
    @Autowired AuthService auth;

    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;

    @Test
    void driverCanTakeNextOrderWhilePreviousAwaitsPayment() throws Exception {
        // --- 注册并准备一个在线、已开城、已上报位置的司机 ---
        String user = "bgpay_driver_" + System.nanoTime();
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
        String bearer = "Bearer " + login.path("token").asText();

        eligibility.approveAndBind(login.path("user").path("id").asLong(), "陕A10202", "ECONOMY");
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
        http.perform(put("/api/driver-user-work-status").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"workStatus":"ONLINE","expectedVersion":1}
                                """))
                .andExpect(status().isOk());

        String passenger = passenger("background_first");
        String order1 = createAndAccept(bearer, passenger);
        // 报价订单到达终点释放运力，提交实际里程后才允许收款。
        driveToDestination(bearer, order1);
        http.perform(post("/api/pricing/orders/" + order1 + "/settle-and-request")
                .header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"distanceKm":7,"durationMinutes":15}
                        """)).andExpect(status().isOk());

        JsonNode order1Detail = body(http.perform(get("/api/order/" + order1)
                .header("Authorization", bearer)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(7, order1Detail.path("data").path("status").asInt(), "第一单结算后应进入待支付");

        // 覆盖旧账单被近期已付款订单挤出列表的情形。
        for (int i = 0; i < 31; i++) {
            db.update("""
                    INSERT INTO ride_orders(passenger_id,driver_id,city,origin_name,destination_name,distance_km,amount,status)
                    SELECT passenger_id,driver_id,city,origin_name,destination_name,distance_km,amount,'PAID'
                    FROM ride_orders WHERE id=?
                    """, order1);
        }
        JsonNode background = body(http.perform(get("/api/order/background").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
        assertEquals(31, background.size());
        assertEquals(order1, background.get(30).path("orderId").asText());
        assertEquals(7, background.get(30).path("status").asInt());

        JsonNode freed = body(http.perform(get("/api/work-status").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("ONLINE", freed.path("data").path("workStatus").asText(), "到达终点后司机应恢复可接单");
        assertTrue(freed.path("data").path("currentOrderId").asText("").isEmpty(),
                "到达终点后不应再占用当前订单");

        // 旧单待支付期间，司机可以立即接第二单
        String order2 = createAndAccept(bearer, passenger("background_second"));
        assertNotNull(order2);

        JsonNode busy = body(http.perform(get("/api/work-status").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("BUSY", busy.path("data").path("workStatus").asText());
        assertEquals(order2, busy.path("data").path("currentOrderId").asText());

        // 第二单接单后真正完成旧单的模拟付款，验证旧单确认不会释放第二单的运力。
        payOrder(passenger, order1, 200);
        JsonNode paid = body(http.perform(get("/api/order/" + order1).header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(8, paid.at("/data/status").asInt());
        JsonNode order2Detail = body(http.perform(get("/api/order/" + order2)
                .header("Authorization", bearer)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(2, order2Detail.path("data").path("status").asInt(), "第二单应保持接单状态，不受旧单影响");

        JsonNode stillCurrent = body(http.perform(get("/api/order/current").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(order2, stillCurrent.path("data").path("orderId").asText(), "当前订单应仍为第二单");
    }

    private String passenger(String username) {
        auth.register(username, "test-password-123", "PASSENGER");
        return "Bearer " + auth.login(username, "test-password-123").get("token");
    }

    private String createAndAccept(String bearer, String passenger) throws Exception {
        JsonNode created = bookTrip(passenger);
        String orderId = created.get("orderId").asText();
        assertEquals("PUSHED", created.get("dispatchStatus").asText());

        JsonNode detail = body(http.perform(get("/api/order/" + orderId)
                .header("Authorization", bearer)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        int version = detail.path("data").path("version").asInt();
        JsonNode accepted = body(http.perform(put("/api/order").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderId":"%s","action":"ACCEPT","expectedVersion":%d}
                                """.formatted(orderId, version)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(2, accepted.path("data").path("status").asInt());
        return orderId;
    }

    private void driveToDestination(String bearer, String orderId) throws Exception {
        for (String action : new String[]{"DEPART_PICKUP", "ARRIVE_PICKUP", "BOARD", "ARRIVE_DEST"}) {
            if (action.equals("ARRIVE_DEST")) {
                http.perform(post("/api/point/upload").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"orderId":"%s","lng":108.948874,"lat":34.351068,"seq":2}
                                """.formatted(orderId))).andExpect(status().isOk());
            }
            JsonNode current = body(http.perform(get("/api/order/" + orderId)
                    .header("Authorization", bearer)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            int version = current.path("data").path("version").asInt();
            http.perform(put("/api/order").header("Authorization", bearer)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"orderId":"%s","action":"%s","expectedVersion":%d}
                                    """.formatted(orderId, action, version)))
                    .andExpect(status().isOk());
        }
    }

    private JsonNode body(String raw) throws Exception {
        return json.readTree(raw);
    }
}
