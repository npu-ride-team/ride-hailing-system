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
import static org.junit.jupiter.api.Assertions.assertTrue;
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
        "spring.datasource.url=jdbc:h2:mem:unified_flow_test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "rh.integration.demo-enabled=true"
})
@AutoConfigureMockMvc
class UnifiedFlowTest {

    @Autowired
    MockMvc http;
    @Autowired
    ObjectMapper json;
    @Autowired
    StringRedisTemplate redis;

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

        JsonNode work = body(http.perform(put("/api/driver-user-work-status").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"workStatus":"ONLINE","expectedVersion":1}
                                """))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals("ONLINE", work.path("data").path("workStatus").asText());

        JsonNode created = body(http.perform(post("/__mock__/order").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cityCode":"XIAN","originLng":108.940174,"originLat":34.341568,
                                 "originAddress":"当前位置","destAddress":"目的地"}
                                """))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        String orderId = created.path("data").path("order").path("orderId").asText();
        assertEquals(200, created.path("data").path("dispatch").path("status").asInt());
        assertEquals(driverId, created.path("data").path("dispatch").path("body").path("data").path("driverId").asText());

        JsonNode detail = body(http.perform(get("/api/order/" + orderId).header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(1, detail.path("data").path("status").asInt());

        int version = detail.path("data").path("version").asInt();
        // ARRIVE_DEST 已内含"自动发起收款"，不再单独调用 REQUEST_PAY
        for (String action : new String[]{"ACCEPT", "DEPART_PICKUP", "ARRIVE_PICKUP", "BOARD",
                "ARRIVE_DEST"}) {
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
        assertEquals(7, finalOrder.path("data").path("status").asInt());
        assertTrue(version >= 7);
    }

    private JsonNode body(String raw) throws Exception {
        return json.readTree(raw);
    }
}
