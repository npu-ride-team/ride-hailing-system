package cn.npu.ride;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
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
        "spring.datasource.url=jdbc:h2:mem:background_payment_test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "rh.integration.demo-enabled=true"
})
@AutoConfigureMockMvc
class BackgroundPaymentTest {

    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired StringRedisTemplate redis;

    @BeforeEach
    void cleanRedis() {
        // 有 Redis 时清理历史序号/GEO；无 Redis 时业务侧已有 MySQL 降级，测试不应因此失败。
        try {
            var keys = redis.keys("dispatch:seq:*");
            if (keys != null && !keys.isEmpty()) redis.delete(keys);
            var geo = redis.keys("geo:drivers:*");
            if (geo != null && !geo.isEmpty()) redis.delete(geo);
        } catch (RuntimeException ignored) {
            // Redis 是可选依赖：CI runner 或本地未启动时跳过清理
        }
    }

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

        http.perform(post("/api/integration/demo-driver").header("Authorization", bearer))
                .andExpect(status().isOk());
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

        String order1 = createAndAccept(bearer);
        // 走到到达终点：应自动发起收款(状态7)，同时把司机释放回 ONLINE
        driveToDestination(bearer, order1);

        JsonNode order1Detail = body(http.perform(get("/api/order/" + order1)
                .header("Authorization", bearer)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(7, order1Detail.path("data").path("status").asInt(), "第一单应自动进入待支付");

        JsonNode freed = body(http.perform(get("/api/work-status").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("ONLINE", freed.path("data").path("workStatus").asText(), "到达终点后司机应恢复可接单");
        assertTrue(freed.path("data").path("currentOrderId").asText("").isEmpty(),
                "到达终点后不应再占用当前订单");

        // 旧单待支付期间，司机可以立即接第二单
        String order2 = createAndAccept(bearer);
        assertNotNull(order2);

        JsonNode busy = body(http.perform(get("/api/work-status").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("BUSY", busy.path("data").path("workStatus").asText());
        assertEquals(order2, busy.path("data").path("currentOrderId").asText());

        // 旧单的"支付完成"通知不应把司机的新单状态清掉：
        // 这里用顾客支付路径需要账单，演示单无账单，故直接验证"旧单仍可查询、新单仍是当前单"。
        JsonNode order2Detail = body(http.perform(get("/api/order/" + order2)
                .header("Authorization", bearer)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(2, order2Detail.path("data").path("status").asInt(), "第二单应保持接单状态，不受旧单影响");

        JsonNode stillCurrent = body(http.perform(get("/api/order/current").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(order2, stillCurrent.path("data").path("orderId").asText(), "当前订单应仍为第二单");
    }

    private String createAndAccept(String bearer) throws Exception {
        JsonNode created = body(http.perform(post("/__mock__/order").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cityCode":"XIAN","originLng":108.940174,"originLat":34.341568,
                                 "originAddress":"当前位置","destAddress":"目的地"}
                                """))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        String orderId = created.path("data").path("order").path("orderId").asText();
        assertEquals(200, created.path("data").path("dispatch").path("status").asInt());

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
