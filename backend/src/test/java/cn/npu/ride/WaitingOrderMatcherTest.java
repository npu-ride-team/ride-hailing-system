package cn.npu.ride;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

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
import com.rh.dispatch.domain.service.DispatchTimeoutJob;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:waiting_match;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.port=1", "rh.dispatch.timeout-scan-interval-ms=3600000"})
@AutoConfigureMockMvc
class WaitingOrderMatcherTest extends CachedRouteTestSupport {
    private static final double LNG = 108.94, LAT = 34.34;
    @Autowired
    AuthService auth;
    @Autowired
    MockMvc http;
    @Autowired
    JdbcTemplate db;
    @Autowired
    ObjectMapper json;
    @Autowired
    DriverEligibilityService eligibility;
    @Autowired
    DispatchTaskRepository tasks;
    @Autowired
    DispatchTimeoutJob timeouts;
    @Autowired
    PricingService pricing;
    @Autowired
    DriverPresence presence;
    @Autowired
    com.rh.dispatch.domain.service.WorkStatusService work;
    @Autowired
    com.rh.dispatch.infra.persistence.OnlineDurationRepository durations;
    @Autowired
    cn.npu.ride.integration.WaitingOrderMatcher matcher;

    @Test
    void voluntaryPremiumCarReceivesEconomyOrderAtPassengerTier() throws Exception {
        String city = "LOWER";
        pricing.city(city, "西安测试兼接", true);
        pricing.rule(city, "ECONOMY", BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);
        String id = book(register("economy_pax", "PASSENGER"), city);
        String driver = register("premium_opt", "DRIVER");
        long driverId = auth.user(driver).id();
        String plate = "陕A98176";
        IdentityFixture.submit(db, driverId, plate, "PREMIUM", city);
        eligibility.approveAndBind(driverId, plate, "PREMIUM");
        call(driver, put("/api/driver/additional-services"),
            Map.of("plateNo", plate, "vehicleType", "PREMIUM", "additionalServiceTypes", new String[] {"ECONOMY"}),
            200);
        call(driver, put("/api/city/setting"), Map.of("cityCodes", new String[] {city}, "expectedVersion", 0), 200);
        online(driver);
        upload(driver, 1, 10, true);
        assertEquals(uid(driver), active(id).driverId());
        assertEquals("ECONOMY",
            call(driver, get("/api/dispatch/tasks/current"), null, 200).at("/data/serviceType").asText());
        accept(driver, id);
        assertEquals("PREMIUM", eligibility.detail(driverId).get("vehicleType"));
        assertEquals("ECONOMY", db.queryForObject("""
            SELECT r.vehicle_type FROM fare_order_quotes f JOIN fare_quotes q ON f.quote_id=q.id
            JOIN fare_rules r ON r.id=q.rule_id WHERE f.order_id=?
            """, String.class, id));
    }

    @Test
    void onlineStatisticsClipYesterdayAndIncludeCurrentSession() {
        var day = Times.startOfDay(java.time.LocalDate.of(2026, 5, 2));
        String driver = "7900123";
        durations.open(driver, "online-midnight", day.minusSeconds(120));
        durations.closeOpen(driver, day.plusSeconds(15), "OFFLINE");
        durations.open(driver, "online-current", day.plusSeconds(60));
        assertEquals(55L, work.onlineSecondsToday(driver, day.plusSeconds(100)));
    }

    @Test
    void disconnectAndHeartbeatExpiryStopOffersButProtectCurrentRide() throws Exception {
        String city = city("OFFLINE");
        String rider = register("offline_pax", "PASSENGER");
        String id = book(rider, city);
        String d = driver("offline_d", city, "ECONOMY");
        online(d);
        upload(d, 1, 20, true);
        String driverId = uid(d);
        assertEquals(driverId, active(id).driverId());
        auth.logout(d);
        assertFalse(auth.find(Long.parseLong(driverId)).online());
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        assertEquals(1,
            db.queryForObject(
                "SELECT COUNT(*) FROM t_driver_online_duration WHERE driver_id=? AND ended_at IS NOT NULL",
                Integer.class, driverId));

        String replacement = driver("offline_next", city, "ECONOMY");
        online(replacement);
        upload(replacement, 1, 20, true);
        db.update("UPDATE t_driver_heartbeat SET seen_ms=? WHERE driver_id=?",
            Instant.now().minusSeconds(100).toEpochMilli(), uid(replacement));
        presence.expire();
        assertEquals("OFFLINE", call(replacement, get("/api/work-status"), null, 200).at("/data/workStatus").asText());
        assertEquals("DISCONNECTED",
            call(replacement, get("/api/work-status"), null, 200).at("/data/lastCloseReason").asText());
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());

        String busy = driver("offline_busy", city, "ECONOMY");
        online(busy);
        upload(busy, 1, 20, true);
        long version = accept(busy, id);
        eligibility.setDisabled(Long.parseLong(uid(busy)), true, "临时停派");
        assertFalse(auth.user(busy).online());
        assertEquals("BUSY", call(busy, get("/api/work-status"), null, 200).at("/data/workStatus").asText());
        assertEquals(uid(busy), active(id).driverId());
        call(rider, post("/api/order/" + id + "/cancel"), Map.of("expectedVersion", version), 200);
        assertEquals("OFFLINE", call(busy, get("/api/work-status"), null, 200).at("/data/workStatus").asText());
        var stats = call(busy, get("/api/bill/statistics"), null, 200).path("data");
        assertEquals(1L, stats.path("todayOrderCount").asLong());
        assertEquals(1L, stats.path("cancelledCount").asLong());
        assertEquals(0L, stats.path("todayNetFen").asLong(-1));
    }

    @Test
    void missedDispatchRecoversFromPersistentWindowAndManualRenewal() throws Exception {
        var city = city("RECOVER");
        var rider = register("recover_pax", "PASSENGER");
        var driver = driver("recover_d", city, "ECONOMY");
        var id = book(rider, city);
        // 老订单尚无补派记录，乘客页面手动重派应重新开启匹配窗口。
        db.update("DELETE FROM t_dispatch_recovery WHERE order_id=?", id);
        call(rider, post("/api/orders/" + id + "/redispatch"), null, 200);
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM t_dispatch_recovery WHERE order_id=? AND until_ms>?",
            Integer.class, id, Instant.now().toEpochMilli()));
        db.update("UPDATE t_dispatch_recovery SET until_ms=0, retry_at=0 WHERE order_id=?", id);
        online(driver);
        upload(driver, 1, 15, true);
        matcher.recover();
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        // 模拟建单提交后、发送派单请求前进程中断，下一轮由后台扫描原单。
        db.update("UPDATE t_dispatch_recovery SET until_ms=? WHERE order_id=?",
            Instant.now().plusSeconds(300).toEpochMilli(), id);
        matcher.recover();
        var attempt = active(id);
        assertEquals(uid(driver), attempt.driverId());
        matcher.recover();
        call(rider, post("/api/order/" + id + "/dispatch"), null, 200);
        assertEquals(attempt.attemptId(), active(id).attemptId());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM t_dispatch_task WHERE order_id=?", Integer.class, id));
    }

    @Test
    void concurrentPassengersCannotOccupySameDriver() throws Exception {
        var city = city("MANY");
        var driver = driver("many_d", city, "ECONOMY");
        online(driver);
        upload(driver, 1, 15, true);
        var first = register("many_first", "PASSENGER");
        var second = register("many_second", "PASSENGER");
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> {
                start.await();
                return placeOrder(first, city, LNG, LAT);
            });
            var b = pool.submit(() -> {
                start.await();
                return placeOrder(second, city, LNG, LAT);
            });
            start.countDown();
            String x = a.get(15, TimeUnit.SECONDS).path("orderId").asText();
            String y = b.get(15, TimeUnit.SECONDS).path("orderId").asText();
            assertNotEquals(x, y);
            assertNotEquals(tasks.findActiveByOrderId(x).isPresent(), tasks.findActiveByOrderId(y).isPresent());
            assertEquals(1, tasks.findActiveByDriver(uid(driver)).size());
        }
    }

    @Test
    void distantDriverCanSeeAndAcceptTheFirstOffer() throws Exception {
        String city = city("FAR");
        String driver = driver("far_driver", city, "ECONOMY");
        online(driver);
        call(driver, post("/api/point/upload"), Map.of("lng", 109.4, "lat", LAT, "seq", 1, "accuracyM", 10), 200);
        var order = placeOrder(register("far_rider", "PASSENGER"), city, LNG, LAT);
        String id = order.get("orderId").asText();
        assertEquals("PUSHED", order.path("dispatchStatus").asText());
        var offer = call(driver, get("/api/dispatch/tasks/current"), null, 200).path("data");
        assertEquals(id, offer.path("orderId").asText());
        assertEquals(1, offer.path("round").asInt());
        String push = db.queryForObject("""
            SELECT payload FROM t_event_outbox WHERE event_type='ORDER_PUSH' AND aggregate_id=?
            """, String.class, "order:" + id);
        assertTrue(json.readTree(push).at("/payload/pickupDistanceMeters").asInt() > 40000);
        accept(driver, id);
        assertEquals("BUSY", call(driver, get("/api/work-status"), null, 200).at("/data/workStatus").asText());
    }

    @Test
    void competingDispatchSkipsLockedDriverWithoutAbandoningOtherReadyCandidates() throws Exception {
        String city = city("CONTEND");
        String passenger = register("contend_passenger", "PASSENGER");
        String nearest = driver("contend_near", city, "ECONOMY");
        String next = driver("contend_next", city, "ECONOMY");
        online(nearest);
        online(next);
        upload(nearest, 1, 10, true);
        call(next, post("/api/point/upload"), Map.of("lng", LNG + 0.15, "lat", LAT, "seq", 1, "accuracyM", 10), 200);
        // 最近司机的工作行被占用，首轮应继续尝试十多公里外的合格司机。
        try (var connection = db.getDataSource().getConnection(); var hold =
            connection.prepareStatement("SELECT driver_id FROM t_driver_work_status WHERE driver_id=? FOR UPDATE")) {
            connection.setAutoCommit(false);
            hold.setString(1, uid(nearest));
            try (var rs = hold.executeQuery()) {
                assertTrue(rs.next());
                String id = placeOrder(passenger, city, LNG, LAT).path("orderId").asText();
                assertEquals(uid(next), active(id).driverId());
                assertEquals(1, active(id).round());
                assertTrue(tasks.findActiveByDriver(uid(nearest)).isEmpty());
                assertEquals(1, tasks.findActiveByDriver(uid(next)).size());
            } finally {
                connection.rollback();
            }
        }
    }

    @Test
    void onlyOneLocationSourceCanWriteUntilExplicitTakeoverOrExpiry() throws Exception {
        String city = city("LEASE");
        String order = book(register("lease_passenger", "PASSENGER"), city);
        String driver = driver("lease_driver", city, "ECONOMY");
        online(driver);
        upload(driver, 1, 10, true);
        long version = accept(driver, order);
        version = act(driver, order, version, "DEPART_PICKUP", 200);
        assertTrue(report(driver, order, 2, "DEVICE", "phone", false).path("accepted").asBoolean());
        version = act(driver, order, version, "ARRIVE_PICKUP", 200);
        act(driver, order, version, "BOARD", 200);

        String second = "Bearer " + auth.login("lease_driver", "Test-match-742!").get("token");
        // 同一窗口标识不跨会话授权，模拟来源也不自动抢占。
        assertEquals("SOURCE_IN_USE", report(second, order, 3, "DEVICE", "phone", false).path("reason").asText());
        assertEquals("SOURCE_IN_USE", report(driver, order, 3, "SIMULATION", "demo", false).path("reason").asText());
        assertEquals("SEQ_OUT_OF_ORDER", report(second, order, 2, "SIMULATION", "demo", true).path("reason").asText());
        assertTrue(report(driver, order, 3, "DEVICE", "phone", false).path("accepted").asBoolean());
        assertTrue(report(second, order, 4, "SIMULATION", "demo", true).path("accepted").asBoolean());
        assertEquals("SOURCE_IN_USE", report(driver, order, 5, "DEVICE", "phone", false).path("reason").asText());
        assertEquals("SOURCE_IN_USE",
            call(driver, post("/api/point/upload"), Map.of("lng", LNG, "lat", LAT, "accuracyM", 10, "seq", 5), 200)
                .at("/data/reason").asText());
        assertTrue(report(second, order, 5, "SIMULATION", "demo", false).path("accepted").asBoolean());
        assertTrue(report(driver, order, 6, "DEVICE", "phone", true).path("accepted").asBoolean());
        assertEquals("SOURCE_IN_USE", report(driver, order, 7, "DEVICE", "other", false).path("reason").asText());
        db.update("UPDATE t_driver_location_lease SET expires_ms=0 WHERE driver_id=?", uid(driver));
        assertTrue(report(driver, order, 7, "DEVICE", "other", false).path("accepted").asBoolean());
        assertEquals(6,
            db.queryForObject("SELECT COUNT(*) FROM t_driver_location WHERE order_id=?", Integer.class, order));
    }

    private JsonNode report(String driver, String order, int seq, String source, String window, boolean takeover)
        throws Exception {
        return call(driver, post("/api/point/upload"), Map.of("orderId", order, "lng", LNG, "lat", LAT, "accuracyM", 10,
            "seq", seq, "source", source, "reporterId", window, "takeover", takeover), 200).path("data");
    }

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
        assertEquals("NO_DRIVER",
            call(pax, post("/api/orders/" + id + "/redispatch"), null, 200).path("dispatchStatus").asText());
        upload(driver, 2, -1, false);
        upload(driver, 2, 201, false);
        assertEquals(1,
            db.queryForObject("SELECT COUNT(*) FROM t_driver_location WHERE driver_id=?", Integer.class, uid));
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        upload(driver, 2, 200, true);
        assertEquals(uid, active(id).driverId());
        long version = accept(driver, id);
        for (String action : new String[] {"DEPART_PICKUP", "ARRIVE_PICKUP"}) {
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
        db.update("UPDATE t_dispatch_task SET responded_at=? WHERE order_id=? AND status='EXPIRED'",
            Times.toDb(Instant.now().minusSeconds(80)), id);
        upload(first, 3, 15, true);
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        upload(second, 3, 15, true);
        assertEquals(uid(second), active(id).driverId());
        assertTrue(tasks.triedDrivers(id).contains(uid(first)));
    }

    @Test
    void onlyQualifiedIdleDriverInRightCityAndVehicleReceivesOffer() throws Exception {
        String city = city("LOCAL");
        String otherCity = city("NORTH");
        String pax = register("local_passenger", "PASSENGER");
        String driver = driver("local_driver", city, "ECONOMY");
        online(driver);
        String elsewhere = book(register("other_passenger", "PASSENGER"), otherCity);
        String id = book(pax, city);
        String wrong = driver("other_vehicle", city, "PREMIUM");
        online(wrong);
        upload(wrong, 1, 10, true);
        assertTrue(tasks.findActiveByOrderId(id).isEmpty());
        // 唯一匹配车型的司机后上报位置，距上车点约 42 公里，仍应立即补派。
        call(driver, post("/api/point/upload"), Map.of("lng", 109.4, "lat", LAT, "seq", 1), 200);
        assertEquals(uid(driver), active(id).driverId());
        assertEquals(1, active(id).round());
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
            var one = pool.submit(() -> {
                start.await();
                upload(a, 1, 10, true);
                return true;
            });
            var two = pool.submit(() -> {
                start.await();
                upload(b, 1, 10, true);
                return true;
            });
            start.countDown();
            assertTrue(one.get(15, TimeUnit.SECONDS));
            assertTrue(two.get(15, TimeUnit.SECONDS));
        }
        assertNotNull(active(id));
        assertEquals(1, tasks.triedDrivers(id).size());
        assertEquals(1,
            db.queryForObject("SELECT COUNT(*) FROM t_event_outbox WHERE event_type='ORDER_PUSH' AND aggregate_id=?",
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
        return call(driver, put("/api/order"), Map.of("orderId", id, "action", action, "expectedVersion", version),
            code).at("/data/version").asLong();
    }

    private String city(String city) {
        pricing.city(city, "西安测试" + city, true);
        pricing.rule(city, "ECONOMY", BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);
        pricing.rule(city, "PREMIUM", BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);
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
        String plate = "陕A" + String.format("%05d", id);
        IdentityFixture.submit(db, id, plate, vehicle, city);
        eligibility.approveAndBind(id, plate, vehicle);
        call(token, put("/api/city/setting"), Map.of("cityCodes", new String[] {city}, "expectedVersion", 0), 200);
        return token;
    }

    private void online(String token) throws Exception {
        call(token, put("/api/driver-user-work-status"), Map.of("workStatus", "ONLINE", "expectedVersion", 1), 200);
    }

    private void upload(String driver, long seq, int accuracy, boolean expected) throws Exception {
        var data = call(driver, post("/api/point/upload"),
            Map.of("lng", LNG, "lat", LAT, "seq", seq, "accuracyM", accuracy), 200).path("data");
        assertEquals(expected, data.get("accepted").asBoolean());
        if (!expected) {
            assertEquals("INACCURATE", data.path("reason").asText());
        }
    }

    private String uid(String token) {
        return Long.toString(auth.user(token).id());
    }

    private String register(String name, String role) {
        String password = "Test-match-742!";
        auth.register(name, password, role);
        return "Bearer " + auth.login(name, password).get("token");
    }

    private JsonNode call(String token, MockHttpServletRequestBuilder request, Object body, int expected)
        throws Exception {
        if (token != null) {
            request.header("Authorization", token);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        }
        var response = http.perform(request).andExpect(status().is(expected)).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray());
    }
}
