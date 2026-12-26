package cn.npu.ride;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:booking;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
        "spring.data.redis.port=1"})
@AutoConfigureMockMvc
class BookingFlowTest extends CachedRouteTestSupport {
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate db;
    @Autowired
    MockMvc http;
    @Autowired
    ObjectMapper json;
    @Autowired
    AuthService auth;
    @Autowired
    OrderService orders;
    @Autowired
    DriverEligibilityService eligibility;
    static final String PASSWORD = "test-password-123";

    String user(String role) {
        String name = role + System.nanoTime();
        if (role.equals("ADMIN")) {
            auth.bootstrapAdmin(name, PASSWORD);
        } else {
            auth.register(name, PASSWORD, role);
        }
        return "Bearer " + auth.login(name, PASSWORD).get("token");
    }

    JsonNode call(String token, MockHttpServletRequestBuilder req, Object data, int expected) throws Exception {
        var response = http.perform(req.header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(data))).andExpect(status().is(expected)).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).path("data");
    }

    Map<String, Object> booking(String p) throws Exception {
        var routeId = cacheRoute(108.940174, 34.341568, 108.948, 34.334, 1500, 360);
        var price = call(p, post("/api/order/quote"),
            Map.of("routeId", routeId, "cityCode", "XIAN", "carType", "ECONOMY"), 200);
        assertEquals(1000, price.path("amountFen").asInt());
        return Map.of("quoteId", price.path("quoteId").asText(), "routeId", routeId, "carType", "ECONOMY",
            "originAddress", "西安起点", "destAddress", "西安终点");
    }

    JsonNode create(String p, Map<String, Object> b, int expected) throws Exception {
        return call(p, post("/api/order/add").header("Idempotency-Key", "booking-1"), b, expected);
    }

    JsonNode action(String d, String id, String action, int version, int status) throws Exception {
        return call(d, put("/api/order"), Map.of("orderId", id, "action", action, "expectedVersion", version), status);
    }

    @Autowired
    cn.npu.ride.integration.BookingService service;

    @org.springframework.transaction.annotation.Transactional
    @Test
    void hallClaim() throws Exception {
        String p = user("PASSENGER"), d = user("DRIVER"), other = user("DRIVER");
        online(d);
        online(other);
        var b = booking(p);
        long id = service
            .create(auth.user(p), "hall", new cn.npu.ride.integration.BookingService.Booking((String)b.get("quoteId"),
                (String)b.get("routeId"), "ECONOMY", "西安起点", "西安终点"))
            .id();
        var rows = direct(d, get("/api/travel/hall"), null, 200);
        assertTrue(
            java.util.stream.StreamSupport.stream(rows.spliterator(), false).anyMatch(r -> r.get("id").asLong() == id));
        String path = "/api/travel/hall/" + id + "?version=1";
        direct(p, post(path), null, 403);
        direct(d, post(path), null, 200);
        direct(other, post(path), null, 409);
        assertEquals(auth.user(d).id(), orders.detail(auth.user(p), id).get("driver_id"));
    }

    @org.springframework.test.annotation.DirtiesContext(
        methodMode = org.springframework.test.annotation.DirtiesContext.MethodMode.AFTER_METHOD)
    @Test
    void safeTrip() throws Exception {
        String p = user("PASSENGER"), d = user("DRIVER"), a = user("ADMIN");
        online(d);
        var body = new java.util.HashMap<>(booking(p));
        body.put("usePin", true);
        String id = create(p, body, 200).get("orderId").asText();
        String path = "/api/travel/" + id;
        action(d, id, "ACCEPT", 1, 200);
        action(d, id, "DEPART_PICKUP", 2, 200);
        action(d, id, "ARRIVE_PICKUP", 3, 200);
        var pin = direct(p, post(path + "/pin"), null, 200).get("pin").asText();
        assertFalse(direct(d, post(path + "/pin"), null, 200).has("pin"));
        var key = direct(p, post(path + "/share?revoke=false"), null, 200).get("secret").asText();
        direct("", post("/api/travel/shared"), Map.of("secret", key), 200);
        direct(p, post(path + "/share?revoke=true"), null, 200);
        direct("", post("/api/travel/shared"), Map.of("secret", key), 404);
        direct(d, get("/api/travel/board?city=XIAN"), null, 403);
        direct(a, get("/api/travel/board?city=XIAN"), null, 200);
        direct(a, get("/api/travel/track/" + id), null, 200);
        direct(d, get("/api/travel/hall"), null, 200);
        direct(d, get("/api/travel/area?city=XIAN"), null, 200);
        action(d, id, "BOARD", 4, 409);
        for (int i = 0; i < 5; i++) {
            assertFalse(direct(d, post(path + "/verify"), Map.of("pin", "bad"), 200).get("ok").asBoolean());
        }
        direct(d, post(path + "/verify"), Map.of("pin", pin), 409);
        pin = direct(p, post(path + "/pin?reset=true"), null, 200).get("pin").asText();
        assertTrue(direct(d, post(path + "/verify"), Map.of("pin", pin), 200).get("ok").asBoolean());
        action(d, id, "BOARD", 4, 200);
        assertFalse(direct(p, post(path + "/pin"), null, 200).has("pin"));
    }

    JsonNode direct(String token, MockHttpServletRequestBuilder req, Object data, int expected) throws Exception {
        return json.readTree(http
            .perform(req.header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(data)))
            .andExpect(status().is(expected)).andReturn().getResponse().getContentAsByteArray());
    }

    @Autowired
    Reservations reservations;

    private static final String RESERVATIONS = "/api/travel/reservations";

    @org.springframework.transaction.annotation.Transactional
    @Test
    void reserveAndRoute() throws Exception {
        String p = user("PASSENGER");
        var b = booking(p);
        String leg = cacheRoute(108.948, 34.334, 108.962, 34.332, 1600, 340);
        var route = call(p, get("/api/travel/via?city=XIAN&legs=" + b.get("routeId") + "," + leg), null, 200);
        assertEquals(3100, route.get("distanceMeters").asInt());
        String quote = (String)b.get("quoteId");
        direct(p, post(RESERVATIONS + "?due=" + (System.currentTimeMillis() + 130000)), b, 200);
        db.update("UPDATE ride_reservation SET due_ms=? WHERE quote_id=?", System.currentTimeMillis() - 1, quote);
        reservations.tick();
        direct(p, post(RESERVATIONS + "/" + quote + "/cancel"), null, 409);
        var sent = direct(p, get(RESERVATIONS).param("quoteId", quote), null, 200);
        assertEquals("SENT", sent.at("/0/state").asText());
        assertTrue(sent.at("/0/order_id").asLong() > 0);
    }

    @org.springframework.transaction.annotation.Transactional
    @Test
    void pendingAndJustCancelledReservationsStayVisibleAmongLaterCancelledTrips() throws Exception {
        String rider = user("PASSENGER");
        long passenger = auth.user(rider).id();
        var body = booking(rider);
        String quote = (String)body.get("quoteId");
        long due = System.currentTimeMillis() + 130000;
        for (int i = 1; i <= 20; i++) {
            db.update("""
                INSERT INTO ride_reservation(quote_id,passenger_id,due_ms,state) VALUES(?,?,?,'CANCELLED')
                """, "previous-" + i, passenger, due + i * 1000);
        }
        var created = direct(rider, post(RESERVATIONS + "?due=" + due), body, 200);
        assertEquals(20, created.size());
        assertEquals(quote, created.at("/0/quote_id").asText());
        assertEquals("PENDING", created.at("/0/state").asText());
        assertEquals(created, direct(rider, get(RESERVATIONS), null, 200));
        assertEquals("previous-20", created.at("/1/quote_id").asText());
        direct(rider, post(RESERVATIONS + "?due=" + due), body, 409);
        var cancelled = direct(rider, post(RESERVATIONS + "/" + quote + "/cancel"), null, 200);
        assertEquals(20, cancelled.size());
        assertEquals(quote, cancelled.at("/0/quote_id").asText());
        assertEquals("CANCELLED", cancelled.at("/0/state").asText());
        direct(rider, post(RESERVATIONS + "/" + quote + "/cancel"), null, 409);
        var recent = direct(rider, get(RESERVATIONS), null, 200);
        assertEquals(20, recent.size());
        assertEquals("previous-1", recent.at("/19/quote_id").asText());
        var exact = direct(rider, get(RESERVATIONS).param("quoteId", quote), null, 200);
        assertEquals(1, exact.size());
        assertEquals(cancelled.get(0), exact.get(0));
        assertEquals(0, direct(rider, get(RESERVATIONS).param("quoteId", "previous-"), null, 200).size());
    }

    @org.springframework.transaction.annotation.Transactional
    @Test
    void reservationAccessRequiresThePassengerAndAnExactValidQuote() throws Exception {
        String rider = user("PASSENGER"), other = user("PASSENGER");
        var body = booking(rider);
        String quote = (String)body.get("quoteId");
        String reserve = RESERVATIONS + "?due=" + (System.currentTimeMillis() + 130000);
        String cancel = RESERVATIONS + "/" + quote + "/cancel";
        direct(rider, post(reserve), body, 200);
        direct("", get(RESERVATIONS), null, 401);
        for (String token : new String[] {user("DRIVER"), user("ADMIN")}) {
            direct(token, get(RESERVATIONS), null, 403);
            direct(token, get(RESERVATIONS).param("quoteId", quote), null, 403);
            direct(token, post(reserve), body, 403);
            direct(token, post(cancel), null, 403);
        }
        assertEquals(0, direct(other, get(RESERVATIONS).param("quoteId", quote), null, 200).size());
        direct(other, post(reserve), body, 409);
        direct(other, post(cancel), null, 409);
        direct(rider, post(RESERVATIONS + "/missing/cancel"), null, 409);
        String tooLong = "x".repeat(37);
        for (String invalid : new String[] {"", " ", "bad quote", tooLong}) {
            direct(rider, get(RESERVATIONS).param("quoteId", invalid), null, 400);
        }
        direct(rider, get(RESERVATIONS).param("quoteId", quote, quote), null, 400);
        direct(rider, get(RESERVATIONS).param("quoteId[]", quote), null, 400);
        direct(rider, post(RESERVATIONS + "/" + tooLong + "/cancel"), null, 400);
        var unchanged = direct(rider, get(RESERVATIONS).param("quoteId", quote), null, 200);
        assertEquals(1, unchanged.size());
        assertEquals("PENDING", unchanged.at("/0/state").asText());
    }

    @Test
    void passengerToPaymentAndRefund() throws Exception {
        String p = user("PASSENGER"), d = user("DRIVER"), other = user("DRIVER"), admin = user("ADMIN");
        var b = booking(p);
        var created = create(p, b, 200);
        String id = created.path("orderId").asText();
        assertEquals("FAILED", created.path("dispatchStatus").asText());
        assertEquals(id, create(p, b, 200).path("orderId").asText());
        create(p, booking(p), 409);
        online(d);
        var retry = call(p, post("/api/order/" + id + "/dispatch"), null, 200);
        assertEquals("PUSHED", retry.path("dispatchStatus").asText());
        call(other, get("/api/order/" + id), null, 403);
        action(other, id, "ACCEPT", 1, 403);
        action(d, id, "ACCEPT", 1, 200);
        action(d, id, "DEPART_PICKUP", -1, 400);
        action(d, id, "DEPART_PICKUP", 1, 409);
        action(d, id, "ARRIVE_PICKUP", 2, 409);
        int version = 2;
        for (String step : java.util.List.of("DEPART_PICKUP", "ARRIVE_PICKUP", "BOARD")) {
            var next = call(d, get("/api/order/" + id + "/actions"), null, 200).get(0);
            assertEquals(step, next.path("action").asText());
            assertTrue(next.path("allowed").asBoolean());
            action(d, id, step, version++, 200);
        }
        assertEquals("ARRIVE_DEST",
            call(d, get("/api/order/" + id + "/actions"), null, 200).get(0).path("action").asText());
        call(p, post("/api/order/" + id + "/cancel"), Map.of("expectedVersion", 5), 409);
        action(d, id, "ARRIVE_DEST", 5, 422);
        call(d, post("/api/point/upload"),
            Map.of("lng", 108.948, "lat", 34.334, "seq", 2, "accuracyM", 20, "orderId", id), 200);
        assertEquals(6, action(d, id, "ARRIVE_DEST", 5, 200).path("status").asInt());
        var paymentAction = call(d, get("/api/order/" + id + "/actions"), null, 200).get(0);
        assertEquals("REQUEST_PAY", paymentAction.path("action").asText());
        assertTrue(paymentAction.path("allowed").asBoolean());
        assertFalse(paymentAction.has("settlementPath"));
        call(d, post("/api/pricing/orders/" + id + "/settle-and-request"),
            Map.of("distanceKm", 1.5, "durationMinutes", 6), 410);
        assertEquals(7, action(d, id, "REQUEST_PAY", 6, 200).path("status").asInt());
        assertEquals(7, call(p, get("/api/order/current"), null, 200).path("status").asInt());
        var pay = Map.of("requestKey", "pay-1", "channel", "ALIPAY", "outcome", "SUCCESS");
        for (int i = 0; i < 2; i++) {
            call(p, post("/api/finance/orders/" + id + "/payments"), pay, 200);
        }
        assertTrue(call(p, get("/api/order/current"), null, 200).isNull());
        assertEquals(800, call(d, get("/api/bill/statistics"), null, 200).path("todayIncomeFen").asInt());
        call(admin, post("/api/finance/orders/" + id + "/refunds"),
            Map.of("amount", 2, "reason", "测试退款", "password", PASSWORD, "requestKey", "refund-1"), 200);
        var detail = call(admin, get("/dev-api/order/detail?orderId=" + id), null, 200);
        var stats = call(d, get("/api/bill/statistics"), null, 200);
        assertEquals(160, stats.path("todayRefundFen").asInt());
        assertEquals(640, stats.path("todayNetFen").asInt());
        assertEquals(8, detail.path("status").asInt());
        assertEquals(8, detail.path("version").asInt());
        assertEquals(1, detail.path("payments").size());
        assertEquals(1, detail.path("refunds").size());
        orders.recordRefund(Long.parseLong(id), detail.path("refunds").get(0).path("id").asText());
        assertEquals(9, call(p, get("/api/order/" + id + "/detail"), null, 200).path("events").size());
        assertEquals(1, call(d, get("/api/order/get-all-orders?statusGroup=PAID"), null, 200).path("total").asInt());
        assertFalse(call(d, get("/api/order/" + id + "/detail"), null, 200).has("payments"));
        offline(d);
    }

    @Test
    void adminInterruptGeneratesOnePayableBillEvenIfDriverIsUnreachable() throws Exception {
        String p = user("PASSENGER"), d = user("DRIVER"), admin = user("ADMIN");
        String id = create(p, booking(p), 200).path("orderId").asText();
        online(d);
        call(p, post("/api/order/" + id + "/dispatch"), null, 200);
        action(d, id, "ACCEPT", 1, 200);
        action(d, id, "DEPART_PICKUP", 2, 200);
        action(d, id, "ARRIVE_PICKUP", 3, 200);
        action(d, id, "BOARD", 4, 200);
        var incident = Map.of("version", 5, "reason", "司机失联，已核实提前结束");
        call(admin, post("/api/journeys/" + id + "/interrupt"), incident, 200);
        call(admin, post("/api/journeys/" + id + "/interrupt"), incident, 409);
        assertEquals(7, call(p, get("/api/order/current"), null, 200).path("status").asInt());
        call(p, post("/api/finance/orders/" + id + "/payments"),
            Map.of("requestKey", "interrupt-pay", "channel", "ALIPAY", "outcome", "SUCCESS"), 200);
        offline(d);
    }

    void online(String d) throws Exception {
        long id = auth.user(d).id();
        IdentityFixture.submit(db, id, "陕B" + String.format("%05d", id), "ECONOMY");
        eligibility.approveAndBind(id, "陕B" + String.format("%05d", id), "ECONOMY");
        call(d, put("/api/city/setting"), Map.of("cityCodes", new String[] {"XIAN"}, "expectedVersion", 0), 200);
        call(d, post("/api/point/upload"), Map.of("lng", 108.940174, "lat", 34.341568, "seq", 1, "accuracyM", 20), 200);
        call(d, put("/api/driver-user-work-status"), Map.of("workStatus", "ONLINE", "expectedVersion", 1), 200);
    }

    void offline(String d) throws Exception {
        call(d, put("/api/driver-user-work-status"), Map.of("workStatus", "OFFLINE", "expectedVersion",
            call(d, get("/api/work-status"), null, 200).path("version").asLong()), 200);
    }

    @Test
    void cancelReleasesDriverAndGuardsAgainstStaleChanges() throws Exception {
        String passenger = user("PASSENGER"), driver = user("DRIVER");
        online(driver);
        String id = create(passenger, booking(passenger), 200).path("orderId").asText();
        action(driver, id, "ACCEPT", 1, 200);
        call(passenger, post("/api/order/" + id + "/cancel"), Map.of("expectedVersion", 1), 409);
        action(driver, id, "DEPART_PICKUP", 2, 200);
        call(driver, post("/api/order/" + id + "/cancel"), Map.of("expectedVersion", 3), 400);
        var cancel = Map.of("expectedVersion", 3, "reason", "车辆故障");
        for (int i = 0; i < 2; i++) {
            assertEquals(9, call(driver, post("/api/order/" + id + "/cancel"), cancel, 200).path("status").asInt());
        }
        assertEquals("ONLINE", call(driver, get("/api/work-status"), null, 200).path("workStatus").asText());
        var detail = call(passenger, get("/api/order/" + id + "/detail"), null, 200);
        assertEquals(4, detail.path("events").size());
        assertEquals("车辆故障", detail.path("cancellation").path("reason").asText());
        action(driver, id, "ARRIVE_PICKUP", 4, 409);
        offline(driver);
    }

    @Test
    void reassignmentAndLocationRecoveryAcrossDriverSessions() throws Exception {
        String p = user("PASSENGER"), first = user("DRIVER"), second = user("DRIVER");
        online(first);
        String id = create(p, booking(p), 200).path("orderId").asText();
        online(second);
        String attempt = call(first, get("/api/dispatch/tasks/current"), null, 200).path("attemptId").asText();
        call(first, post("/api/dispatch/tasks/" + attempt + "/reject"), Map.of("reasonCode", "DRIVER_REJECT"), 200);
        var next = call(second, get("/api/dispatch/tasks/current"), null, 200);
        assertEquals(2, next.path("round").asInt());
        action(first, id, "ACCEPT", 1, 403);
        action(second, id, "ACCEPT", 1, 200);
        call(p, post("/api/passenger/orders/" + id + "/cancel"), Map.of(), 409);

        // 新标签页从 1 开始时应能恢复序号，首轮司机及取消后的迟到请求不能写入轨迹。
        var upload = post("/api/point/upload");
        var duplicate =
            call(second, upload, Map.of("lng", 108.94, "lat", 34.34, "accuracyM", 20, "orderId", id, "seq", 1), 200);
        assertFalse(duplicate.path("accepted").asBoolean(true));
        assertEquals(1, duplicate.path("lastSeq").asInt());
        var fix = Map.of("lng", 108.94, "lat", 34.34, "accuracyM", 20, "orderId", id, "seq", 2);
        call(first, post("/api/point/upload"), fix, 403);
        assertTrue(call(second, post("/api/point/upload"), fix, 200).path("accepted").asBoolean());
        assertEquals(1, call(p, get("/api/point/track/" + id), null, 200).path("totalPoints").asInt());
        call(p, post("/api/order/" + id + "/cancel"), Map.of("expectedVersion", 2), 200);
        call(second, post("/api/point/upload"),
            Map.of("lng", 108.94, "lat", 34.34, "accuracyM", 20, "orderId", id, "seq", 3), 403);
        assertEquals(1, call(second, get("/api/bill/statistics"), null, 200).path("cancelledCount").asInt());
        offline(first);
        offline(second);
    }

    @Test
    void concurrentCreationReplaysOneOrder() throws Exception {
        String passenger = user("PASSENGER");
        var b = booking(passenger);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> create(passenger, b, 200));
            var second = pool.submit(() -> create(passenger, b, 200));
            assertEquals(first.get().path("orderId").asText(), second.get().path("orderId").asText());
        }
        assertEquals(1, call(passenger, get("/api/order/get-all-orders"), null, 200).path("total").asInt());
        var changed = new java.util.HashMap<>(b);
        changed.put("destAddress", "另一个目的地");
        create(passenger, changed, 409);
        var current = call(passenger, get("/api/order/current-order-detail"), null, 200);
        String id = current.path("orderId").asText();
        assertTrue(call(passenger, get("/api/order/" + id + "/actions"), null, 200).get(0).path("allowed").asBoolean());
        call(passenger, post("/api/order/" + id + "/cancel"), Map.of("expectedVersion", 1), 200);
        http.perform(get("/api/order/current").header("X-Dev-User-Id", "1").header("X-Dev-Role", "PASSENGER"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void historyCancellationValidatesJsonAndPreservesTheAuditNote() throws Exception {
        String passenger = user("PASSENGER"), admin = user("ADMIN");
        String id = create(passenger, booking(passenger), 200).path("orderId").asText();
        String path = "/api/orders/" + id + "/cancel";
        var input = Map.of("reason", "临时封路 & 乘客改期", "expectedVersion", 1);
        call(admin, post(path).param("expectedVersion", "2"), input, 400);
        call(admin, post(path), Map.of("reason", "缺少版本"), 400);
        call(admin, post(path), Map.of("expectedVersion", 1, "reason", "  "), 400);
        call(admin, post(path), Map.of("expectedVersion", 0, "reason", "过期指令"), 409);
        call(admin, post(path), input, 200);
        var detail = call(admin, get("/dev-api/order/detail?orderId=" + id), null, 200);
        assertEquals("ADMIN", detail.path("cancellation").path("actor_role").asText());
        assertEquals(input.get("reason"), detail.path("cancellation").path("reason").asText());
        assertEquals(2, detail.path("version").asInt());
    }

    @Test
    void unversionedCancellationKeepsTheFirstReasonAndRequiresAPassenger() throws Exception {
        String passenger = user("PASSENGER");
        String admin = user("ADMIN");
        String id = create(passenger, booking(passenger), 200).path("orderId").asText();
        String path = "/api/orders/" + id + "/cancel";
        call(admin, post(path).param("reason", "版本缺失"), null, 409);
        call(passenger, post(path).param("reason", "改乘地铁"), null, 200);
        call(passenger, post(path).param("reason", "迟到的重试"), null, 200);
        var detail = call(admin, get("/dev-api/order/detail?orderId=" + id), null, 200);
        assertEquals(9, detail.path("status").asInt());
        assertEquals(2, detail.path("version").asInt());
        assertEquals("改乘地铁", detail.path("cancellation").path("reason").asText());
    }

    @Test
    void visibilityAndCancellation() throws Exception {
        String p = user("PASSENGER"), other = user("PASSENGER"), admin = user("ADMIN");
        var b = booking(p);
        call(p, post("/api/order/add"), b, 400);
        create(other, b, 404);
        String id = create(p, b, 200).path("orderId").asText();
        call(other, get("/api/order/" + id + "/detail"), null, 403);
        call(other, post("/api/order/" + id + "/cancel"), Map.of("expectedVersion", 1), 403);
        call(p, get("/dev-api/order/list"), null, 403);
        call(p, get("/api/order/get-all-orders?size=101"), null, 400);
        call(p, get("/api/order/get-all-orders?startDate=2020-01-01&endDate=2019-12-31"), null, 400);
        assertEquals(1,
            call(p, get("/api/order/get-all-orders?startDate=2020-01-01"), null, 200).path("total").asInt());
        call(admin, put("/dev-api/order/status"),
            Map.of("orderId", id, "targetStatus", 8, "expectedVersion", 1, "reason", "错误"), 409);
        call(admin, put("/dev-api/order/status"),
            Map.of("orderId", id, "targetStatus", 9, "expectedVersion", 1, "reason", "异常"), 200);
        call(p, post("/api/order/" + id + "/dispatch"), null, 409);
        assertEquals(9, create(p, b, 200).path("status").asInt());
        assertEquals(1, call(admin, get("/dev-api/order/list?orderNo=" + id + "&statusGroup=CANCELLED"), null, 200)
            .path("total").asInt());
        assertEquals(0, call(other, get("/api/order/get-all-orders"), null, 200).path("total").asInt());
        // 超出12个月的用户查询自动截断，管理员仍可按原订单号审计。
        db.update("UPDATE ride_orders SET created_at=? WHERE id=?",
            java.sql.Timestamp.from(java.time.Instant.now().minus(400, java.time.temporal.ChronoUnit.DAYS)), id);
        assertEquals(0,
            call(p, get("/api/order/get-all-orders?startDate=2020-01-01"), null, 200).path("total").asInt());
        assertEquals(1, call(admin, get("/dev-api/order/list?orderNo=" + id), null, 200).path("total").asInt());
    }
}
