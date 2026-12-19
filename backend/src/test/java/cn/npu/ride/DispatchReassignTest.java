package cn.npu.ride;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.time.Times;
import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.model.TaskStatus;
import com.rh.dispatch.domain.service.DispatchTimeoutJob;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * C 模块补齐回归：多轮重派（拒单/超时）、乘客下单与进度/轨迹越权、取消后停派、今日统计。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:dispatch_reassign_test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "rh.integration.demo-enabled=true"
})
@AutoConfigureMockMvc
class DispatchReassignTest {

    private static final double PICKUP_LNG = 108.940174;
    private static final double PICKUP_LAT = 34.341568;
    /** 距上车点约 4km：在 5km 档内、3km 档外。 */
    private static final double FAR_4KM_LNG = PICKUP_LNG + 0.0435;
    /** 距上车点约 7km：在 8km 档内、5km 档外。 */
    private static final double FAR_7KM_LNG = PICKUP_LNG + 0.0761;

    @Autowired
    MockMvc http;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate db;
    @Autowired
    DispatchTaskRepository taskRepository;
    @Autowired
    DispatchTimeoutJob timeoutJob;
    @Autowired
    StringRedisTemplate redis;

    @BeforeEach
    void resetDispatchTables() {
        db.update("DELETE FROM t_dispatch_task");
        db.update("DELETE FROM t_driver_location");
        db.update("DELETE FROM t_driver_work_status");
        db.update("DELETE FROM t_driver_online_duration");
        db.update("DELETE FROM t_event_outbox");
        try {
            var seqKeys = redis.keys("dispatch:seq:*");
            if (seqKeys != null && !seqKeys.isEmpty()) redis.delete(seqKeys);
            var geoKeys = redis.keys("geo:drivers:*");
            if (geoKeys != null && !geoKeys.isEmpty()) redis.delete(geoKeys);
        } catch (RuntimeException ignored) {
            // Redis 可选：未启动时业务侧走 MySQL 降级
        }
    }

    private record Actor(String id, String bearer) {
    }

    @Test
    void rejectReassignsToNextCandidateWithEscalatingRadiusAndStopsAfterMaxRounds() throws Exception {
        Actor d1 = createOnlineDriver("fa1", PICKUP_LNG, PICKUP_LAT);
        Actor d2 = createOnlineDriver("fa2", FAR_4KM_LNG, PICKUP_LAT);
        Actor d3 = createOnlineDriver("fa3", FAR_7KM_LNG, PICKUP_LAT);

        String orderId = createDemoOrder(d1, "reject");
        JsonNode first = currentTask(d1);
        assertEquals(1, first.path("round").asInt());
        String attempt1 = first.path("attemptId").asText();

        // 第 1 轮拒单 → 第 2 轮（5km）派给 4km 的 d2，且不再派给已拒的 d1
        JsonNode r1 = reject(d1, attempt1);
        assertTrue(r1.path("data").path("reassigned").asBoolean());
        String attempt2 = r1.path("data").path("nextAttemptId").asText();
        JsonNode second = currentTask(d2);
        assertEquals(attempt2, second.path("attemptId").asText());
        assertEquals(2, second.path("round").asInt());
        assertTrue(currentTask(d1).isNull(), "已拒司机不应再收到同一订单任务");

        // 第 2 轮拒单 → 第 3 轮（8km）派给 7km 的 d3
        JsonNode r2 = reject(d2, attempt2);
        assertTrue(r2.path("data").path("reassigned").asBoolean());
        String attempt3 = r2.path("data").path("nextAttemptId").asText();
        JsonNode third = currentTask(d3);
        assertEquals(attempt3, third.path("attemptId").asText());
        assertEquals(3, third.path("round").asInt());

        // 第 3 轮拒单 → 超过 maxRounds，不再重派，记录 NO_DRIVER 事件
        JsonNode r3 = reject(d3, attempt3);
        assertFalse(r3.path("data").path("reassigned").asBoolean());
        assertTrue(r3.path("data").path("closed").asBoolean());

        List<DispatchTask> tasks = taskRepository.findByOrderId(orderId);
        assertEquals(3, tasks.size());
        assertEquals(1, tasks.get(0).round());
        assertEquals(2, tasks.get(1).round());
        assertEquals(3, tasks.get(2).round());
        assertTrue(tasks.stream().allMatch(task -> task.status() == TaskStatus.REJECTED));
        assertTrue(taskRepository.findActiveByOrderId(orderId).isEmpty());
        assertEquals(1, countNoDriverEvents(orderId));
    }

    @Test
    void timeoutExpiresAndReassignsToNextCandidate() throws Exception {
        Actor d1 = createOnlineDriver("ft1", PICKUP_LNG, PICKUP_LAT);
        Actor d2 = createOnlineDriver("ft2", FAR_4KM_LNG, PICKUP_LAT);
        String orderId = createDemoOrder(d1, "timeout");

        DispatchTask active = taskRepository.findActiveByOrderId(orderId).orElseThrow();
        assertEquals(1, active.round());
        assertEquals(d1.id(), active.driverId());

        // 模拟 30 秒未响应：把过期时间改到过去，让超时扫描任务处理
        db.update("UPDATE t_dispatch_task SET expires_at=? WHERE id=?",
                Times.toDb(Instant.now().minusSeconds(5)), active.id());
        timeoutJob.expireOverdueTasks();

        DispatchTask expired = taskRepository.findByAttemptId(active.attemptId()).orElseThrow();
        assertEquals(TaskStatus.EXPIRED, expired.status());
        DispatchTask next = taskRepository.findActiveByOrderId(orderId).orElseThrow();
        assertEquals(2, next.round());
        assertEquals(d2.id(), next.driverId());
        assertEquals(TaskStatus.PUSHED, next.status());
    }

    @Test
    void passengerOrderTrackingPermissionsAndCancelStopDispatch() throws Exception {
        Actor d1 = createOnlineDriver("fp1", PICKUP_LNG, PICKUP_LAT);
        createOnlineDriver("fp2", FAR_4KM_LNG, PICKUP_LAT);
        Actor p1 = createUser("passenger_one", "PASSENGER");
        Actor other = createUser("passenger_two", "PASSENGER");

        JsonNode created = postJson("/api/passenger/orders", p1.bearer(), """
                {"cityCode":"XIAN","originLng":108.940174,"originLat":34.341568,"originAddress":"上车点A",
                 "destLng":108.948874,"destLat":34.351068,"destAddress":"目的地B",
                 "distanceMeters":1500,"durationSeconds":300}
                """);
        String orderId = created.path("data").path("orderId").asText();
        assertFalse(orderId.isBlank());
        assertEquals(200, created.path("data").path("dispatch").path("status").asInt());

        // 订单本人可查进度；其他乘客被拒绝
        JsonNode detail = getJson("/api/order/" + orderId, p1.bearer());
        assertEquals(1, detail.path("data").path("status").asInt());
        assertEquals(p1.id(), detail.path("data").path("passengerId").asText());
        http.perform(get("/api/order/" + orderId).header("Authorization", other.bearer()))
                .andExpect(status().isForbidden());

        // 轨迹越权：非本单乘客 403 SUBSCRIBE_FORBIDDEN；本单乘客可查
        String denied = http.perform(get("/api/point/track/" + orderId).header("Authorization", other.bearer()))
                .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString();
        assertEquals("SUBSCRIBE_FORBIDDEN", json.readTree(denied).path("code").asText());
        http.perform(get("/api/point/track/" + orderId).header("Authorization", p1.bearer()))
                .andExpect(status().isOk());

        // 取消：订单 CANCELLED，有效派单任务关闭；已取消订单不会继续有效派单
        JsonNode cancelled = postJson("/api/passenger/orders/" + orderId + "/cancel", p1.bearer(), "{}");
        assertEquals(9, cancelled.path("data").path("status").asInt());
        assertEquals("CANCELLED", db.queryForObject(
                "SELECT status FROM ride_orders WHERE id=?", String.class, Long.parseLong(orderId)));
        assertTrue(taskRepository.findActiveByOrderId(orderId).isEmpty());
        assertEquals(0, db.queryForObject(
                "SELECT COUNT(*) FROM t_dispatch_task WHERE order_id=? AND status='PUSHED'",
                Integer.class, orderId));

        // 今日统计：司机可查，乘客被拒
        http.perform(get("/api/bill/statistics").header("Authorization", d1.bearer()))
                .andExpect(status().isOk());
        http.perform(get("/api/bill/statistics").header("Authorization", p1.bearer()))
                .andExpect(status().isForbidden());
    }

    private int countNoDriverEvents(String orderId) {
        Integer count = db.queryForObject(
                "SELECT COUNT(*) FROM ride_events WHERE order_id=? AND action='NO_DRIVER_AVAILABLE'",
                Integer.class, Long.parseLong(orderId));
        return count == null ? 0 : count;
    }

    private Actor createUser(String prefix, String role) throws Exception {
        String username = prefix + "_" + Long.toString(System.nanoTime(), 36);
        http.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"test-password-123\",\"role\":\"%s\"}"
                                .formatted(username, role)))
                .andExpect(status().isOk());
        JsonNode login = json.readTree(http.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"test-password-123\"}".formatted(username)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        return new Actor(login.path("user").path("id").asText(), "Bearer " + login.path("token").asText());
    }

    private Actor createOnlineDriver(String prefix, double lng, double lat) throws Exception {
        Actor driver = createUser(prefix, "DRIVER");
        http.perform(post("/api/integration/demo-driver").header("Authorization", driver.bearer()))
                .andExpect(status().isOk());
        http.perform(put("/api/city/setting").header("Authorization", driver.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cityCodes":["XIAN"],"expectedVersion":0}
                                """))
                .andExpect(status().isOk());
        http.perform(post("/api/point/upload").header("Authorization", driver.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"lng":%s,"lat":%s,"accuracyM":20,"seq":1}
                                """.formatted(lng, lat)))
                .andExpect(status().isOk());
        http.perform(put("/api/driver-user-work-status").header("Authorization", driver.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"workStatus":"ONLINE","expectedVersion":1}
                                """))
                .andExpect(status().isOk());
        return driver;
    }

    private String createDemoOrder(Actor driver, String tag) throws Exception {
        String raw = http.perform(post("/__mock__/order").header("Authorization", driver.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"cityCode":"XIAN","originLng":%s,"originLat":%s,
                                 "originAddress":"测试上车点","destAddress":"测试目的地"}
                                """.formatted(PICKUP_LNG, PICKUP_LAT)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode node = json.readTree(raw);
        assertEquals(200, node.path("data").path("dispatch").path("status").asInt(), tag + " 派单应成功");
        return node.path("data").path("order").path("orderId").asText();
    }

    private JsonNode currentTask(Actor driver) throws Exception {
        return getJson("/api/dispatch/tasks/current", driver.bearer()).path("data");
    }

    private JsonNode reject(Actor driver, String attemptId) throws Exception {
        return postJson("/api/dispatch/tasks/" + attemptId + "/reject", driver.bearer(),
                "{\"reasonCode\":\"DRIVER_REJECT\"}");
    }

    private JsonNode getJson(String url, String bearer) throws Exception {
        ResultActions actions = http.perform(get(url).header("Authorization", bearer))
                .andExpect(status().isOk());
        return json.readTree(actions.andReturn().getResponse().getContentAsString());
    }

    private JsonNode postJson(String url, String bearer, String body) throws Exception {
        ResultActions actions = http.perform(post(url).header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        return json.readTree(actions.andReturn().getResponse().getContentAsString());
    }
}
