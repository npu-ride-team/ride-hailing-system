package cn.npu.ride;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:identity_flow;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.port=1"})
@AutoConfigureMockMvc
class IdentityWorkflowTest extends CachedRouteTestSupport {
    @Autowired
    AuthService auth;
    @Autowired
    MockMvc http;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    JdbcTemplate db;
    @Autowired
    DriverEligibilityService eligibility;
    @Autowired
    OrderService orders;
    @Autowired
    com.rh.notify.domain.service.ConnectionRegistry streams;
    private static final String PASSWORD = "Test-only-2026!";
    private static final Map<String, String> DELIVERED = new HashMap<>();

    @TestConfiguration
    static class TestSms {
        @Bean
        @Primary
        PhoneCodes testCodes() {
            return new PhoneCodes(Clock.systemUTC(), DELIVERED::put);
        }
    }

    private String token(String name, String role) {
        if ("ADMIN".equals(role)) {
            auth.bootstrapAdmin(name, PASSWORD);
        } else {
            auth.register(name, PASSWORD, role);
        }
        return "Bearer " + auth.login(name, PASSWORD).get("token");
    }

    private JsonNode request(String token, MockHttpServletRequestBuilder req, Object data, int expected)
        throws Exception {
        if (token != null) {
            req.header("Authorization", token);
        }
        if (data != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(data));
        }
        var response = http.perform(req).andExpect(status().is(expected)).andReturn().getResponse();
        return mapper.readTree(response.getContentAsByteArray());
    }

    @Test
    void contactsPrivacyAndSessionRevocationAreScoped() throws Exception {
        String rider = token("safety_rider", "PASSENGER"), other = token("safety_other", "PASSENGER");
        String same = "Bearer " + auth.login("safety_rider", PASSWORD).get("token");
        var contact = Map.of("name", "家人", "phone", "13000000003");
        request(rider, put("/api/personal/contacts"), contact, 200);
        long id = request(rider, get("/api/personal/contacts"), null, 200).at("/0/id").asLong();
        assertTrue(id > 0);
        request(other, delete("/api/personal/contacts/" + id), null, 404);
        assertEquals(0, request(other, get("/api/personal/contacts"), null, 200).size());
        request(rider, delete("/api/personal/contacts/" + id), null, 200);
        request(rider, put("/api/personal/privacy"),
            Map.of("banners", false, "visibleAvatar", false, "greetings", true), 200);
        assertTrue(request(rider, get("/api/personal/privacy"), null, 200).path("greetings").asBoolean());
        assertFalse(request(other, get("/api/personal/privacy"), null, 200).path("greetings").asBoolean());
        assertEquals(2, request(rider, get("/api/personal/devices"), null, 200).path("sessions").size());
        request(rider, delete("/api/personal/devices/others"), null, 200);
        request(same, get("/api/personal"), null, 401);
        request(other, get("/api/personal"), null, 200);
        request(rider, get("/api/personal"), null, 200);
        request(rider, put("/api/personal/email"), Map.of("email", "test@example.com", "code", "000000"), 400);
    }

    @Test
    void independentFormsPreserveTheOtherTabsNewerSettings() throws Exception {
        String rider = token("profile_tabs", "PASSENGER");
        var old = new HashMap<String, Object>(Map.of("gender", "不公开", "birthday", "2000-02-01", "homeCity", "",
            "signature", "旧签名", "nickname", "旧昵称", "carType", "STANDARD", "wishes", List.of("安静乘车"), "routeMode", "0"));
        request(rider, put("/api/personal"), old, 200);
        var original = request(rider, get("/api/personal"), null, 200).path("profile");
        assertEquals("旧签名", original.path("signature").asText());
        assertEquals("STANDARD", original.path("car_type").asText());
        request(rider, put("/api/personal"), Map.of("section", "BASIC", "signature", "新签名", "nickname", "新昵称"), 200);

        var preferences = new HashMap<>(old);
        preferences.put("section", "PREFERENCES");
        preferences.put("carType", "PREMIUM");
        preferences.put("wishes", List.of("需要后备箱", "需要后备箱"));
        preferences.put("routeMode", "12");
        request(rider, put("/api/personal"), preferences, 200);
        assertEquals("新昵称", auth.user(rider).nickname());
        var changed = request(rider, get("/api/personal"), null, 200).path("profile");
        assertEquals("新签名", changed.path("signature").asText());
        assertEquals("需要后备箱", changed.path("wishes").asText());

        var basic = new HashMap<>(old);
        basic.put("section", "BASIC");
        basic.put("signature", "  再次更新  ");
        basic.put("nickname", "新昵称");
        request(rider, put("/api/personal"), basic, 200);
        var saved = request(rider, get("/api/personal"), null, 200).path("profile");
        assertEquals("再次更新", saved.path("signature").asText());
        assertEquals("PREMIUM", saved.path("car_type").asText());
        assertEquals("需要后备箱", saved.path("wishes").asText());
        assertEquals("12", saved.path("route_mode").asText());
    }

    @Test
    void scopedPersonalChangesValidateOnlyTheSelectedFieldsAndSupportExplicitClears() throws Exception {
        String rider = token("profile_patch", "PASSENGER");
        request(rider, put("/api/personal"), Map.of("section", "BASIC", "gender", "女", "birthday", "2000-03-01",
            "wishes", "不适用", "routeMode", "未知路线", "voiceAlert", true), 200);
        db.update("UPDATE ride_personal SET home_city='ARCHIVED' WHERE user_id=?", auth.user(rider).id());
        request(rider, put("/api/personal"), Map.of("section", "PREFERENCES", "homeCity", "ARCHIVED", "birthday",
            "旧日期格式", "nickname", "超".repeat(20), "carType", "ECONOMY"), 200);
        request(rider, put("/api/personal"), Map.of("section", "BASIC", "signature", "只改签名"), 200);
        var result = request(rider, get("/api/personal"), null, 200).path("profile");
        assertEquals("ARCHIVED", result.path("home_city").asText());
        assertTrue(result.hasNonNull("birthday"));
        assertEquals("2000-03-01", db.queryForObject("SELECT birthday FROM ride_personal WHERE user_id=?",
            java.sql.Date.class, auth.user(rider).id()).toString());
        assertEquals("女", result.path("gender").asText());
        assertEquals("ECONOMY", result.path("car_type").asText());
        assertEquals("", auth.user(rider).nickname());
        var clear = mapper.createObjectNode().put("section", "BASIC").putNull("birthday");
        request(rider, put("/api/personal"), clear, 200);
        var cleared = request(rider, get("/api/personal"), null, 200).path("profile");
        assertFalse(cleared.hasNonNull("birthday"));
        assertEquals("只改签名", cleared.path("signature").asText());
        assertEquals("ECONOMY", cleared.path("car_type").asText());
    }

    @Test
    void driverCanSetPreferencesFirstAndToggleOneAlertWithoutResettingTheRest() throws Exception {
        String driver = token("preferences_driver", "DRIVER");
        request(driver, put("/api/personal"), Map.of("section", "PREFERENCES", "voiceAlert", true, "soundAlert", true,
            "orderSort", "RECENT", "routeMode", "13"), 200);
        request(driver, put("/api/personal"), Map.of("section", "BASIC", "signature", "欢迎乘车"), 200);
        request(driver, put("/api/personal"), Map.of("section", "PREFERENCES", "soundAlert", false), 200);
        var profile = request(driver, get("/api/personal"), null, 200).path("profile");
        assertTrue(profile.path("voice_alert").asBoolean());
        assertFalse(profile.path("sound_alert").asBoolean(true));
        assertEquals("RECENT", profile.path("order_sort").asText());
        assertEquals("13", profile.path("route_mode").asText());
        assertEquals("欢迎乘车", profile.path("signature").asText());
        request(driver, put("/api/personal"), Map.of("section", "PREFERENCES", "wishes", List.of("安静乘车")), 400);
        request(driver, put("/api/personal"), Map.of("section", "PREFERENCES", "carType", "STANDARD"), 400);
        request(driver, put("/api/personal"), Map.of("section", "PREFERENCES", "voiceAlert", "false"), 400);
        assertEquals(profile, request(driver, get("/api/personal"), null, 200).path("profile"));
    }

    @Test
    void invalidSectionsOrFieldsDoNotPartiallyChangePersonalRecords() throws Exception {
        String rider = token("profile_invalid", "PASSENGER");
        var original = request(rider, get("/api/personal"), null, 200).path("profile");
        request(rider, put("/api/personal"), mapper.createObjectNode().putNull("section").put("signature", "无效"), 400);
        for (var bad : List.of(Map.of("section", "OTHER", "signature", "无效"), Map.of("section", "BASIC"),
            Map.of("section", "PREFERENCES", "signature", "组别不符"), Map.of("signature", "旧版缺少必填项"),
            Map.of("section", "BASIC", "birthday", "2000-02-31"), Map.of("section", "BASIC", "birthday", "2999-02-01"),
            Map.of("section", "BASIC", "signature", "超".repeat(51)),
            Map.of("section", "BASIC", "signature", "待保存", "nickname", "超".repeat(13)),
            Map.of("section", "BASIC", "nickname", "测试", "homeCity", "ARCHIVED"),
            Map.of("section", "PREFERENCES", "routeMode", "非法"),
            Map.of("section", "PREFERENCES", "wishes", List.of("非法偏好")),
            Map.of("section", "PREFERENCES", "voiceAlert", true))) {
            request(rider, put("/api/personal"), bad, 400);
        }
        assertEquals(original, request(rider, get("/api/personal"), null, 200).path("profile"));
        assertEquals("", auth.user(rider).nickname());
        String admin = token("profile_admin", "ADMIN");
        request(admin, put("/api/personal"), Map.of("section", "BASIC", "signature", "不适用"), 403);
        request(null, put("/api/personal"), Map.of("section", "BASIC", "signature", "登录前"), 401);
    }

    @Test
    void personalSettingsStayPrivateAndWishesFollowOnlyTheAssignedOrder() throws Exception {
        String rider = token("center_rider", "PASSENGER"), other = token("center_other", "PASSENGER");
        String driver = token("center_driver", "DRIVER"), stranger = token("center_driver2", "DRIVER");
        var settings = new HashMap<String, Object>(Map.of("gender", "不公开", "birthday", "2000-02-01", "signature",
            "一路向前", "homeCity", "", "carType", "STANDARD", "wishes", List.of("安静乘车")));
        request(rider, put("/api/personal"), settings, 200);
        assertEquals("一路向前", request(rider, get("/api/personal"), null, 200).at("/profile/signature").asText());
        assertTrue(request(other, get("/api/personal"), null, 200).at("/profile/signature").isMissingNode());
        request(driver, put("/api/personal"), settings, 400);
        settings.put("wishes", List.of("非法偏好"));
        request(rider, put("/api/personal"), settings, 400);
        long uid = auth.user(rider).id(), did = auth.user(driver).id();
        db.update("""
            INSERT INTO ride_orders(passenger_id,driver_id,city,origin_name,destination_name,distance_km,amount,status)
            VALUES (?,?,'XIAN','东门','西门',5,12,'ACCEPTED')
            """, uid, did);
        long order = db.queryForObject("SELECT id FROM ride_orders WHERE passenger_id=?", Long.class, uid);
        journal.record(order, uid, "CREATE", null, null);
        settings.put("wishes", List.of());
        request(rider, put("/api/personal"), settings, 200);
        var style = Map.of("theme", "night", "outfit", "jade", "hat", "flower", "motion", true, "size", "medium",
            "hints", "daily", "medal", "");
        request(rider, put("/api/personal/style"), style, 200);
        assertEquals("jade", request(rider, get("/api/personal/style"), null, 200).path("outfit").asText());
        assertEquals("red", request(other, get("/api/personal/style"), null, 200).path("outfit").asText());
        db.update("UPDATE ride_orders SET status='IN_PROGRESS' WHERE id=?", order);
        String simulation = "/api/personal/orders/" + order + "/simulation";
        request(stranger, put(simulation), null, 404);
        request(driver, put(simulation), null, 200);
        request(driver, put(simulation), null, 200);
        String path = "/api/personal/orders/" + order + "/wishes";
        assertEquals("安静乘车", request(driver, get(path), null, 200).path("wishes").asText());
        request(stranger, get(path), null, 404);
        db.update("UPDATE ride_orders SET status='FINISHED' WHERE id=?", order);
        request(driver, get(path), null, 404);
        for (String account : List.of(rider, driver)) {
            var stats = request(account, get("/api/personal/stats"), null, 200);
            assertEquals(1, stats.at("/totals/trips").asInt());
            assertEquals(0,
                request(account, get("/api/personal/stats?source=normal"), null, 200).at("/totals/trips").asInt());
            assertEquals(1, request(account, get("/api/personal/stats?source=demo&period=month"), null, 200)
                .at("/totals/trips").asInt());
            assertEquals(0, stats.at("/totals/measured").asInt());
        }
        assertEquals(0, request(other, get("/api/personal/stats"), null, 200).at("/totals/trips").asInt());
        db.update(
            "INSERT INTO ride_places(owner_id,label,city_code,address,lng,lat) VALUES (?,'学校','XIAN','东门',108,34)",
            uid);
        long place = db.queryForObject("SELECT id FROM ride_places WHERE owner_id=?", Long.class, uid);
        request(other, put("/api/places/" + place), Map.of("label", "公司"), 404);
        request(rider, put("/api/places/" + place), Map.of("label", "公司"), 200);
        request(other, put("/api/places/order"), List.of(place), 409);
        request(rider, put("/api/places/order"), List.of(place), 200);
        assertEquals("公司", request(rider, get("/api/places"), null, 200).at("/0/label").asText());
    }

    @Autowired
    OrderJournal journal;

    @Test
    void expiryScopeAttemptLimitAndReplay() {
        class Timer extends Clock {
            Instant now = Instant.EPOCH;

            public Instant instant() {
                return now;
            }

            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            public Clock withZone(ZoneId zone) {
                return Clock.fixed(now, zone);
            }
        }
        Timer timer = new Timer();
        String phone = "10000000009";
        PhoneCodes codes = new PhoneCodes(timer, DELIVERED::put);
        codes.send(phone, "LOGIN");
        assertThrows(ApiError.Failure.class, () -> codes.send(phone, "LOGIN"));
        assertThrows(ApiError.Failure.class, () -> codes.consume(phone, "BIND:123", DELIVERED.get(phone)));
        timer.now = timer.now.plusSeconds(300);
        assertThrows(ApiError.Failure.class, () -> codes.consume(phone, "LOGIN", DELIVERED.get(phone)));
        codes.send(phone, "LOGIN");
        for (int i = 0; i < 5; i++) {
            assertThrows(ApiError.Failure.class, () -> codes.consume(phone, "LOGIN", "000000"));
        }
        assertThrows(ApiError.Failure.class, () -> codes.consume(phone, "LOGIN", DELIVERED.get(phone)));
        timer.now = timer.now.plusSeconds(61);
        codes.send(phone, "LOGIN");
        codes.consume(phone, "LOGIN", DELIVERED.get(phone));
        assertThrows(ApiError.Failure.class, () -> codes.consume(phone, "LOGIN", DELIVERED.get(phone)));
    }

    @Test
    void phoneLoginRebindingAndDisableAffectOtherDevices() throws Exception {
        String phone = "10000000001", next = "10000000002";
        request(null, post("/api/auth/sms/send"), Map.of("phone", "xx"), 400);
        request(null, post("/api/auth/sms/send"), Map.of("phone", phone), 200);
        String login = "/api/auth/sms/login";
        var created =
            request(null, post(login), Map.of("phone", phone, "role", "DRIVER", "code", DELIVERED.get(phone)), 200);
        long id = created.path("user").path("id").asLong();
        String bearer = "Bearer " + created.get("token").asText();
        request(bearer, post("/api/identity/phone/send"), Map.of("phone", next), 200);
        request(null, post(login), Map.of("phone", next, "role", "DRIVER", "code", DELIVERED.get(next)), 400);
        request(bearer, put("/api/identity/phone"), Map.of("phone", next, "code", DELIVERED.get(next)), 200);
        request(bearer, get("/api/auth/me"), null, 401);
        assertEquals(id, ((AuthService.User)auth.loginByPhone(next, "DRIVER").get("user")).id());
        assertThrows(ApiError.Failure.class, () -> auth.loginByPhone(next, "PASSENGER"));
        assertTrue(db.queryForList("SELECT user_id FROM ride_identity WHERE phone=?", phone).isEmpty());
        String passenger = token("read_only", "PASSENGER");
        request(passenger, post("/api/identity/phone/send"), Map.of("phone", next), 409);
        String admin = token("contact_admin", "ADMIN");
        var access = "/api/admin/passengers/" + auth.user(passenger).id() + "/access";
        request(passenger, put(access), Map.of("enabled", false), 403);
        request(admin, put(access), Map.of("enabled", false), 200);
        String lookup = "/api/admin/passengers?keyword=read_only&enabled=";
        assertEquals(1, request(admin, get(lookup + "false"), null, 200).path("total").asInt());
        assertEquals(0, request(admin, get(lookup + "true"), null, 200).path("total").asInt());
        request(passenger, get("/api/auth/me"), null, 401);
        assertThrows(ApiError.Failure.class, () -> auth.login("read_only", PASSWORD));
        request(admin, put(access), Map.of("enabled", true), 200);
        request(passenger, get("/api/auth/me"), null, 401);
        assertNotNull(auth.login("read_only", PASSWORD).get("token"));
    }

    private String ticket(String bearer) throws Exception {
        return request(bearer, post("/api/sse/ticket"), null, 200).at("/data/ticket").asText();
    }

    @Test
    void sseLogoutInvalidatesOnlyTheIssuingSessionAndItsUnusedTicket() throws Exception {
        String first = token("sse_passenger", "PASSENGER");
        String second = "Bearer " + auth.login("sse_passenger", PASSWORD).get("token");
        String id = Long.toString(auth.user(first).id());
        request(null, post("/api/sse/ticket"), null, 401);
        String used = ticket(first), unused = ticket(first);
        http.perform(get("/api/connect").param("ticket", used)).andExpect(status().isOk());
        request(null, get("/api/connect").param("ticket", used), null, 401);
        http.perform(get("/api/connect").param("ticket", ticket(second))).andExpect(status().isOk());
        assertEquals(2, streams.sendToUser(id, "PASSENGER", "one", "NOTICE", Map.of()));
        request(first, get("/api/close"), null, 200);
        assertEquals(1, streams.sendToUser(id, "PASSENGER", "separate", "NOTICE", Map.of()));
        http.perform(get("/api/connect").param("ticket", ticket(first))).andExpect(status().isOk());
        auth.logout(first);
        request(null, get("/api/connect").param("ticket", unused), null, 401);
        assertEquals(1, streams.sendToUser(id, "PASSENGER", "two", "NOTICE", Map.of()));
        String admin = token("sse_manager", "ADMIN");
        request(admin, put("/api/admin/passengers/" + id + "/access"), Map.of("enabled", false), 200);
        streams.heartbeat();
        assertEquals(0, streams.sendToUser(id, "PASSENGER", "three", "NOTICE", Map.of()));
    }

    @Test
    void storedStreamClaimsDoNotContainLoginTokensAndLegacyTicketsAreInvalid() throws Exception {
        String login = token("stream_claims", "PASSENGER");
        String id = Long.toString(auth.user(login).id());
        String bearer = login.substring(7);
        var claims =
            new com.rh.notify.domain.model.TicketClaims(id, "PASSENGER", "passenger", AuthService.sessionRef(bearer));
        assertFalse(claims.encode().contains(bearer));
        assertTrue(streams.accepts(com.rh.notify.domain.model.TicketClaims.decode(claims.encode())));
        assertFalse(streams.accepts(com.rh.notify.domain.model.TicketClaims.decode(id + "|PASSENGER|passenger")));
        auth.logout(login);
        assertFalse(streams.accepts(claims));
    }

    @Test
    void passengerDisableAndOrderCreationCannotBothSucceed() throws Exception {
        String passenger = token("blocked_rider", "PASSENGER"), admin = token("order_guard", "ADMIN");
        var admitted = auth.user(passenger);
        var booking = quoteRoute(passenger, "XIAN", cacheRoute(5000, 600));
        String url = "/api/admin/passengers/" + admitted.id() + "/access";
        request(admin, put(url), Map.of("enabled", false), 200);
        // 业务开始前已通过身份校验，取得用户行锁时管理员已经完成停用。
        assertEquals(403, assertThrows(ApiError.Failure.class,
            () -> orders.createQuoted(admitted, booking.get("quoteId"), "甲站", "乙站", "blocked")).status());
        assertEquals(0,
            db.queryForObject("SELECT COUNT(*) FROM ride_orders WHERE passenger_id=?", Integer.class, admitted.id()));
        request(admin, put(url), Map.of("enabled", true), 200);
        String fresh = "Bearer " + auth.login(admitted.username(), PASSWORD).get("token");
        placeOrder(fresh, booking);
        request(admin, put(url), Map.of("enabled", false), 409);
        request(fresh, get("/api/auth/me"), null, 200);
    }

    private String image(int width) throws Exception {
        var stream = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, 96, BufferedImage.TYPE_INT_RGB), "png", stream);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(stream.toByteArray());
    }

    @Test
    void sixPagesEncryptedReviewResubmissionAndVehicleConstraints() throws Exception {
        String driver = token("document_driver", "DRIVER"), passenger = token("photo_passenger", "PASSENGER");
        String admin = token("document_admin", "ADMIN");
        long id = auth.user(driver).id();
        String root = "/api/admin/drivers/" + id;
        String path = "/api/driver/documents";
        String photo = image(128);
        Map<String, String> photos = new LinkedHashMap<>();
        for (String purpose : IdentityImages.PAGES) {
            photos.put(purpose, photo);
        }
        Map<String, String> car = Map.of("plateNo", "陕A01998", "brand", "品牌", "model", "型号", "vehicleType", "ECONOMY",
            "color", "蓝色", "cityCode", "XIAN");
        Map<String,
            Object> form = new HashMap<>(Map.of("realName", "测试人员", "identityNumber", "000000000000000000",
                "licenceNumber", "TEST-LEARNER", "registrationNumber", "TEST-REG", "identityExpiry", "2099-12-31",
                "licenceExpiry", "2099-12-31", "registrationExpiry", "2099-12-31", "vehicle", car, "photos", photos));
        request(passenger, post(path), form, 403);
        form.put("identityExpiry", "2000-01-01");
        request(driver, post(path), form, 400);
        form.put("identityExpiry", "2099-12-31");
        photos.remove("identityFront");
        request(driver, post(path), form, 400);
        photos.put("identityFront", photo);
        request(driver, post(path), form, 200);
        request(driver, post(path), form, 409);
        request(passenger, get(root + "/documents"), null, 403);
        var inspection = request(admin, get(root + "/documents"), null, 200);
        String oldId = inspection.get("applicationId").asText();
        assertFalse(oldId.isBlank());
        assertEquals(oldId, request(admin, get(root + "/documents"), null, 200).get("applicationId").asText());
        assertEquals("TEST-LEARNER", inspection.get("licenceNumber").asText());
        assertEquals(6, inspection.get("photos").size());
        String imageId = inspection.get("photos").get("identityFront").asText();
        String imagePath = "/api/identity/documents/" + imageId;
        request(passenger, get(imagePath), null, 403);
        request(passenger, get("/api/identity/avatars/" + imageId), null, 404);
        var jpeg = http.perform(get(imagePath).header("Authorization", driver)).andExpect(status().isOk()).andReturn()
            .getResponse().getContentAsByteArray();
        assertFalse(
            Arrays.equals(jpeg, db.queryForObject("SELECT photo FROM ride_images WHERE id=?", byte[].class, imageId)));
        request(admin, post(root + "/reject"), Map.of("feedback", ""), 400);
        request(admin, post(root + "/reject"), Map.of("feedback", "请拍摄完整页面"), 409);
        request(admin, post(root + "/reject"), Map.of("applicationId", oldId, "feedback", "请拍摄完整页面"), 200);
        request(admin, post(root + "/approve"), null, 409);
        assertEquals("请拍摄完整页面", request(driver, get(path), null, 200).get("feedback").asText());
        request(driver, post(path), form, 200);
        request(admin, get(imagePath), null, 404);
        // 两个窗口曾打开同一份申请。即使重提时照片、车牌和车型完全没变，旧窗口也不能处理这一批。
        String currentId = request(admin, get(root + "/documents"), null, 200).get("applicationId").asText();
        assertNotEquals(oldId, currentId);
        request(admin, post(root + "/approve"), Map.of("plateNo", "陕A01998", "vehicleType", "ECONOMY"), 409);
        request(admin, post(root + "/approve"),
            Map.of("applicationId", oldId, "plateNo", "陕A01998", "vehicleType", "ECONOMY"), 409);
        request(admin, post(root + "/reject"), Map.of("applicationId", oldId, "feedback", "旧意见"), 409);
        assertEquals(1, request(admin, get(root + "/documents"), null, 200).get("reviews").size());
        var pending = request(admin, get("/api/admin/drivers/page").param("review", "PENDING"), null, 200);
        assertEquals(1, pending.get("total").asInt());
        request(admin, post(root + "/approve"),
            Map.of("applicationId", currentId, "plateNo", "陕A01998", "vehicleType", "ECONOMY"), 200);
        request(admin, post(root + "/reject"), Map.of("applicationId", currentId, "feedback", "重复操作"), 409);
        eligibility.requireEligible(id, "ECONOMY", "XIAN");
        assertThrows(ApiError.Failure.class, () -> eligibility.requireEligible(id, "ECONOMY", "OTHER"));
        String cars = "/api/admin/vehicles";
        request(admin, post(cars), car, 409);
        request(admin, delete(cars).param("plate", "陕A01998").param("confirm", "陕A01998"), null, 409);
        request(admin, delete(root + "/vehicle"), null, 200);
        request(admin, put(cars), car, 200);
        request(admin, delete(cars).param("plate", "陕A01998").param("confirm", "错牌"), null, 400);
        request(admin, delete(cars).param("plate", "陕A01998").param("confirm", "陕A01998"), null, 200);
        assertEquals(0, request(admin, get(cars), null, 200).get("total").asInt());
        assertTrue(request(admin, get(cars + "/changes").param("plate", "陕A01998"), null, 200).size() >= 4);
    }

    @Test
    void invalidAvatarRollsBackIdentityCreationForLegacyAccount() throws Exception {
        String passenger = token("legacy_avatar_profile", "PASSENGER");
        long id = auth.user(passenger).id();
        // Registration creates an identity row; remove it to reproduce a legacy account.
        assertEquals(1, db.update("DELETE FROM ride_identity WHERE user_id=?", id));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM ride_users WHERE id=?", Integer.class, id));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM ride_identity WHERE user_id=?", Integer.class, id));
        long imagesBefore = db.queryForObject("SELECT COUNT(*) FROM ride_images WHERE owner_id=?", Long.class, id);
        long messagesBefore = db.queryForObject("SELECT COUNT(*) FROM ride_messages WHERE recipient=?", Long.class, id);

        request(passenger, put("/api/identity/avatar"), Map.of("image", image(128)), 400);

        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM ride_identity WHERE user_id=?", Integer.class, id));
        assertEquals(imagesBefore,
            db.queryForObject("SELECT COUNT(*) FROM ride_images WHERE owner_id=?", Long.class, id));
        assertEquals(messagesBefore,
            db.queryForObject("SELECT COUNT(*) FROM ride_messages WHERE recipient=?", Long.class, id));
        assertEquals(id, request(passenger, get("/api/auth/me"), null, 200).path("id").asLong());
    }

    @Test
    void avatarAndAdminFieldsValidated() throws Exception {
        String admin = token("contact_profile", "ADMIN");
        String phone = "10000000003";
        request(admin, put("/api/identity/admin-contact"),
            Map.of("name", "Initial Admin", "email", "initial@example.test"), 200);
        assertEquals(1, db.update("UPDATE ride_identity SET phone=? WHERE user_id=?", phone, auth.user(admin).id()));
        var avatar = request(admin, put("/api/identity/avatar"), Map.of("image", image(96)), 200);
        String avatarId = avatar.path("avatarId").asText();
        assertFalse(avatarId.isBlank());
        assertEquals(mapper.valueToTree(Map.of("phone", phone, "name", "Initial Admin", "email", "initial@example.test",
            "avatarId", avatarId, "hasPassword", true)), avatar);

        String name = "\u6d4b\u8bd5\u7ba1\u7406\u5458";
        JsonNode expected = mapper.valueToTree(Map.of("phone", phone, "name", name, "email", "admin@example.test",
            "avatarId", avatarId, "hasPassword", true));
        assertEquals(expected, request(admin, put("/api/identity/admin-contact"),
            Map.of("name", "  " + name + "  ", "email", "admin@example.test"), 200));
        assertEquals(expected, request(admin, get("/api/identity"), null, 200));

        request(admin, put("/api/identity/admin-contact"), Map.of("name", "Changed Admin", "email", "not-an-email"),
            400);
        assertEquals(expected, request(admin, get("/api/identity"), null, 200));
        request(admin, put("/api/identity/admin-contact"), Map.of("name", "1234", "email", "changed@example.test"),
            400);
        assertEquals(expected, request(admin, get("/api/identity"), null, 200));
        request(admin, put("/api/identity/avatar"), Map.of("image", image(128)), 400);
        assertEquals(expected, request(admin, get("/api/identity"), null, 200));

        String passenger = token("contact_profile_passenger", "PASSENGER");
        var passengerProfile = request(passenger, get("/api/identity"), null, 200);
        request(passenger, put("/api/identity/admin-contact"),
            Map.of("name", "Passenger Name", "email", "passenger@example.test"), 403);
        assertEquals(passengerProfile, request(passenger, get("/api/identity"), null, 200));
        assertThrows(ApiError.Failure.class,
            () -> auth.changePassword(auth.user(admin), PASSWORD, "justlettersabc", "justlettersabc"));
    }

    private String grayscaleAvatar(int value) throws Exception {
        var photo = new BufferedImage(96, 96, BufferedImage.TYPE_BYTE_GRAY);
        Arrays.fill(((java.awt.image.DataBufferByte)photo.getRaster().getDataBuffer()).getData(), (byte)value);
        var stream = new ByteArrayOutputStream();
        ImageIO.write(photo, "png", stream);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(stream.toByteArray());
    }

    private void assertAvatar(String bearer, String path, byte[] expected) throws Exception {
        var response = http.perform(get(path).header("Authorization", bearer)).andExpect(status().isOk()).andReturn()
            .getResponse();
        assertEquals("image/jpeg", response.getContentType());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertTrue(Arrays.equals(expected, response.getContentAsByteArray()));
    }

    @Test
    void repeatedAvatarUploadsOnlyNotifyOnceForTheSameNormalizedImage() throws Exception {
        String owner = token("avatar_repeat", "PASSENGER");
        long id = auth.user(owner).id();
        String path = "/api/identity/avatar";
        String black = image(96);
        String grayscale = grayscaleAvatar(0);
        assertNotEquals(black, grayscale);
        var first = request(owner, put(path), Map.of("image", black), 200);
        assertFalse(first.path("avatarId").asText().isBlank());
        assertEquals(first, request(owner, put(path), Map.of("image", black), 200));
        assertEquals(first, request(owner, put(path), Map.of("image", grayscale), 200));
        assertEquals(first, request(owner, get("/api/identity"), null, 200));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM ride_images WHERE owner_id=? AND purpose='avatar'",
            Integer.class, id));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM ride_messages WHERE recipient=? AND content='头像已更新'",
            Integer.class, id));
    }

    @Test
    void onlyOwnerAndAdminCanViewRetiredOrHiddenAvatars() throws Exception {
        String owner = token("avatar_owner", "DRIVER");
        String viewer = token("avatar_viewer", "PASSENGER");
        String admin = token("avatar_reader", "ADMIN");
        String path = "/api/identity/avatar";
        String black = image(96);
        String white = grayscaleAvatar(255);
        byte[] original = IdentityImages.jpeg(black, true);
        byte[] replacement = IdentityImages.jpeg(white, true);
        String prior = path + "s/" + request(owner, put(path), Map.of("image", black), 200).get("avatarId").asText();
        request(null, get(prior), null, 401);
        assertAvatar(viewer, prior, original);
        String current = path + "s/" + request(owner, put(path), Map.of("image", white), 200).get("avatarId").asText();
        assertNotEquals(prior, current);
        request(viewer, get(prior), null, 404);
        assertAvatar(viewer, current, replacement);
        request(owner, put("/api/personal/privacy"), Map.of("visibleAvatar", false), 200);
        request(viewer, get(current), null, 404);
        for (String reader : List.of(owner, admin)) {
            assertAvatar(reader, prior, original);
            assertAvatar(reader, current, replacement);
        }
        request(owner, put("/api/personal/privacy"), Map.of("visibleAvatar", true), 200);
        assertAvatar(viewer, current, replacement);
        request(viewer, get(prior), null, 404);
        long ownerId = auth.user(owner).id();
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM ride_images WHERE owner_id=? AND purpose='avatar'",
            Integer.class, ownerId));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM ride_messages WHERE recipient=? AND content='头像已更新'",
            Integer.class, ownerId));
    }
}
