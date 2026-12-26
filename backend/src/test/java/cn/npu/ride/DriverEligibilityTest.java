package cn.npu.ride;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.dispatch.domain.service.CandidateFilter;
import com.rh.dispatch.domain.service.CitySettingService;
import com.rh.dispatch.domain.service.LocationService;
import com.rh.dispatch.domain.service.WorkStatusService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** T02、T12：审核、车辆、运营资格和工作状态分开验证。 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:driver_eligibility;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.data.redis.port=1"})
@AutoConfigureMockMvc
class DriverEligibilityTest {
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate db;
    private static final String PASSWORD = "Test-car-only-753!";
    @Autowired
    AuthService auth;
    @Autowired
    DriverEligibilityService eligibility;
    @Autowired
    PricingService pricing;
    @Autowired
    CitySettingService cities;
    @Autowired
    WorkStatusService work;
    @Autowired
    LocationService locations;
    @Autowired
    CandidateFilter candidates;
    @Autowired
    MockMvc http;
    @Autowired
    ObjectMapper json;

    @Test
    void additionalServicesAreVoluntaryAndBoundToAnIdleDriversCurrentCar() throws Exception {
        String city = "TIERS", plate = "陕D71047", path = "/api/driver/additional-services";
        pricing.city(city, "西安分级测试", true);
        var one = java.math.BigDecimal.ONE;
        pricing.rule(city, "ECONOMY", java.math.BigDecimal.TEN, one, one, one);
        var user = auth.register("tier_premium", PASSWORD, "DRIVER");
        long id = user.id();
        String driver = token(user.username()), uid = Long.toString(id);
        IdentityFixture.submit(db, id, plate, "PREMIUM", city);
        eligibility.approveAndBind(id, plate, "PREMIUM");
        assertEquals(Set.of("PREMIUM"), eligibility.serviceTypes(id));
        assertThrows(BizException.class, () -> cities.setOperatingCities(uid, List.of(city), null));
        var both = Map.of("plateNo", plate, "vehicleType", "PREMIUM", "additionalServiceTypes",
            List.of("ECONOMY", "STANDARD"));
        var economy = Map.of("plateNo", plate, "vehicleType", "PREMIUM", "additionalServiceTypes", List.of("ECONOMY"));
        var none = Map.of("plateNo", plate, "vehicleType", "PREMIUM", "additionalServiceTypes", List.of());
        auth.register("tier_passenger", PASSWORD, "PASSENGER");
        call(token("tier_passenger"), put(path), economy, 403);
        call(driver, put(path),
            Map.of("plateNo", "陕D00000", "vehicleType", "PREMIUM", "additionalServiceTypes", List.of()), 409);
        call(driver, put(path), both, 409); // 标准型还没有开通，整次修改均不生效
        assertEquals(Set.of("PREMIUM"), eligibility.serviceTypes(id));
        call(driver, put(path), economy, 200);
        cities.setOperatingCities(uid, List.of(city), null);
        work.goOnline(uid, null);
        call(driver, put(path), none, 409);
        work.goOffline(uid, null);
        pricing.rule(city, "STANDARD", java.math.BigDecimal.TEN, one, one, one);
        assertEquals(2, call(driver, put(path), both, 200).get("additionalServiceTypes").size());
        assertEquals(Set.of("PREMIUM", "STANDARD", "ECONOMY"), eligibility.serviceTypes(id));
        call(driver, put(path), economy, 200);
        assertThrows(ApiError.Failure.class, () -> eligibility.requireEligible(id, "STANDARD", city));
        eligibility.requireEligible(id, "ECONOMY", city);
        assertThrows(ApiError.Failure.class, () -> eligibility.requireEligible(id, "ECONOMY", "XIAN"));
        call(driver, put(path), none, 200);
        assertThrows(BizException.class, () -> work.goOnline(uid, null));
        call(driver, put(path), economy, 200);
        auth.bootstrapAdmin("tier_admin", PASSWORD);
        long admin = auth.user(token("tier_admin")).id();
        eligibility.unbind(id, admin);
        eligibility.bind(id, plate, "PREMIUM", admin);
        assertEquals(Set.of("PREMIUM"), eligibility.serviceTypes(id));
    }

    @Test
    void standardCarCannotClaimPremiumService() throws Exception {
        long id = auth.register("tier_standard", PASSWORD, "DRIVER").id();
        String plate = "陕D71048", driver = token("tier_standard");
        IdentityFixture.submit(db, id, plate, "STANDARD");
        eligibility.approveAndBind(id, plate, "STANDARD");
        call(driver, put("/api/driver/additional-services"),
            Map.of("plateNo", plate, "vehicleType", "STANDARD", "additionalServiceTypes", List.of("PREMIUM")), 400);
        assertEquals(Set.of("STANDARD"), eligibility.serviceTypes(id));
        call(driver, put("/api/driver/additional-services"),
            Map.of("plateNo", plate, "vehicleType", "STANDARD", "additionalServiceTypes", List.of("ECONOMY")), 200);
        assertEquals(Set.of("STANDARD", "ECONOMY"), eligibility.serviceTypes(id));
    }

    @Test
    void legacyApprovalCannotBypassVehicleAndRestrictionChecks() throws Exception {
        auth.bootstrapAdmin("vehicle_admin", PASSWORD);
        String admin = token("vehicle_admin");
        var user = auth.register("vehicle_driver", PASSWORD, "DRIVER");
        String driver = token(user.username());
        long id = user.id();
        String root = "/api/admin/drivers/" + id;
        String vehicle = root + "/vehicle";
        var car = Map.of("plateNo", " 陕a12345 ", "vehicleType", "ECONOMY");
        call(driver, put(vehicle), car, 403);
        call(admin, put(vehicle), car, 409);
        call(admin, post(root + "/approve"), null, 409);
        IdentityFixture.submit(db, id, "陕A12345", "ECONOMY");
        call(admin, post(root + "/approve"), Map.of("plateNo", "无效", "vehicleType", "STANDARD"), 400);
        assertFalse(auth.find(id).approved());
        call(admin, post(root + "/approve"), null, 409);
        var approved =
            call(admin, post(root + "/approve"), Map.of("applicationId", DriverDocuments.legacyApplication(id)), 200);
        assertTrue(approved.path("approved").asBoolean());
        assertFalse(approved.path("eligible").asBoolean());
        assertFalse(approved.hasNonNull("plateNo"));
        assertThrows(BizException.class, () -> cities.setOperatingCities(Long.toString(id), List.of("XIAN"), null));
        call(driver, put("/api/driver/online"), Map.of("online", true), 403);
        assertEquals(ErrorCode.DRIVER_NOT_APPROVED,
            assertThrows(BizException.class, () -> work.goOnline(Long.toString(id), null)).errorCode());
        assertFalse(auth.find(id).online());

        assertEquals("陕A12345", call(admin, put(vehicle), car, 200).get("plateNo").asText());
        cities.setOperatingCities(Long.toString(id), List.of("XIAN"), null);
        call(admin, put(vehicle), Map.of("plateNo", "陕A12345", "vehicleType", "UNKNOWN"), 400);
        call(driver, put("/api/driver/online"), Map.of("online", true), 200);
        call(admin, delete(vehicle), null, 409);
        call(admin, post(root + "/approve"), Map.of("plateNo", "陕A99999", "vehicleType", "STANDARD"), 409);
        call(admin, put(root + "/disabled"), Map.of("disabled", true), 200);
        assertFalse(auth.find(id).online());

        call(admin, put(root + "/disabled"), Map.of("disabled", true, "reason", "检查车辆"), 200);
        var own = call(driver, get("/api/driver/eligibility"), null, 200);
        assertTrue(own.get("approved").asBoolean());
        assertFalse(own.get("eligible").asBoolean());
        assertEquals("检查车辆", own.get("disabledReason").asText());
        assertEquals(ErrorCode.DRIVER_DISABLED,
            assertThrows(BizException.class, () -> work.goOnline(Long.toString(id), null)).errorCode());
        call(driver, put("/api/driver/online"), Map.of("online", true), 403);
        assertTrue(call(admin, put(root + "/disabled"), Map.of("disabled", false), 200).get("eligible").asBoolean());
        assertFalse(call(admin, delete(vehicle), null, 200).get("eligible").asBoolean());
        long another = auth.register("next_driver", PASSWORD, "DRIVER").id();
        IdentityFixture.submit(db, another, "陕A12345", "ECONOMY");
        eligibility.approveAndBind(another, "陕A12345", "ECONOMY");
        call(admin, put(vehicle), car, 409);
        call(admin, post("/api/admin/vehicles"), Map.of("plateNo", "京BD12345", "vehicleType", "PREMIUM", "cityCode",
            "XIAN", "brand", "品牌", "model", "车型", "color", "白色"), 200);
        call(admin, put(vehicle), Map.of("plateNo", "京BD12345", "vehicleType", "PREMIUM"), 200);
        assertTrue(Boolean.TRUE.equals(eligibility.detail(id).get("eligible")));
    }

    @Test
    void concurrentClaimsForSamePlateApproveOnlyOneDriver() throws Exception {
        var a = auth.register("vehicle_a", PASSWORD, "DRIVER");
        var b = auth.register("vehicle_b", PASSWORD, "DRIVER");
        IdentityFixture.submit(db, a.id(), "陕U45678", "STANDARD");
        IdentityFixture.submit(db, b.id(), "陕U45678", "STANDARD");
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var futures = List.of(a, b).stream().map(user -> pool.submit(() -> {
                start.await();
                try {
                    eligibility.approveAndBind(user.id(), "陕U45678", "STANDARD");
                    return true;
                } catch (ApiError.Failure ex) {
                    assertEquals(409, ex.status());
                    return false;
                }
            })).toList();
            start.countDown();
            boolean first = futures.get(0).get(10, TimeUnit.SECONDS);
            assertNotEquals(first, futures.get(1).get(10, TimeUnit.SECONDS));
            assertEquals(first, auth.find(a.id()).approved());
            assertEquals(!first, auth.find(b.id()).approved());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void candidateAndOrderRequireMatchingVehicleType() {
        var user = auth.register("vehicle_match", PASSWORD, "DRIVER");
        String id = Long.toString(user.id());
        db.update(
            "INSERT INTO fare_rules(city_code,vehicle_type,version,base_amount,included_km,per_km,per_minute) VALUES('XIAN','STANDARD',1,10,2,2,1)");
        IdentityFixture.submit(db, user.id(), "陕E12345", "STANDARD");
        eligibility.approveAndBind(user.id(), "陕E12345", "STANDARD");
        cities.setOperatingCities(id, List.of("XIAN"), null);
        locations.upload(id, new LocationService.UploadCommand(null, 108.94, 34.341, 10, null, 1));
        work.goOnline(id, null);
        assertTrue(candidates.find("XIAN", 108.94, 34.341, "STANDARD").stream()
            .anyMatch(candidate -> candidate.driverId().equals(id)));
        assertTrue(candidates.find("XIAN", 108.94, 34.341, "ECONOMY").stream()
            .noneMatch(candidate -> candidate.driverId().equals(id)));
        assertThrows(ApiError.Failure.class, () -> eligibility.requireEligible(user.id(), "ECONOMY"));
        work.goOffline(id, null);
    }

    @Test
    void approvalWithMissingOrMismatchedVehicleCannotOperate() throws Exception {
        long id = auth.register("archive_guard", PASSWORD, "DRIVER").id();
        String plate = "陕B01597", driver = token("archive_guard");
        IdentityFixture.submit(db, id, plate, "ECONOMY");
        eligibility.approveAndBind(id, plate, "ECONOMY");
        cities.setOperatingCities(Long.toString(id), List.of("XIAN"), null);
        // 升级旧数据时可能只剩绑定记录，或档案车型与绑定信息不同。
        db.update("UPDATE ride_vehicles SET vehicle_type='PREMIUM' WHERE plate_no=?", plate);
        assertEquals("TYPE_MISMATCH", eligibility.detail(id).get("vehicleProblem"));
        call(driver, put("/api/driver/online"), Map.of("online", true), 403);
        db.update("DELETE FROM ride_vehicles WHERE plate_no=?", plate);
        var state = call(driver, get("/api/driver/eligibility"), null, 200);
        assertEquals("MISSING", state.path("vehicleProblem").asText());
        assertTrue(state.get("approved").asBoolean());
        assertFalse(state.get("eligible").asBoolean());
        call(driver, put("/api/driver/online"), Map.of("online", true), 403);
        auth.bootstrapAdmin("repair_admin", PASSWORD);
        String admin = token("repair_admin");
        call(admin, put("/api/admin/drivers/" + id + "/vehicle"), Map.of("plateNo", plate, "vehicleType", "ECONOMY"),
            409);
        String archive = "/api/admin/drivers/" + id + "/vehicle/archive";
        var car = Map.of("plateNo", plate, "vehicleType", "ECONOMY", "cityCode", "XIAN", "brand", "测试品牌", "model",
            "车型甲", "color", "白色");
        call(driver, get(archive), null, 403);
        call(driver, post(archive), car, 403);
        assertEquals(plate, call(admin, get(archive), null, 200).path("plateNo").asText());
        var changed = new java.util.HashMap<>(car);
        changed.put("vehicleType", "PREMIUM");
        call(admin, post(archive), changed, 409);
        call(admin, post(archive), car, 200);
        call(admin, post(archive), car, 409);
        assertNull(eligibility.detail(id).get("vehicleProblem"));
        locations.upload(Long.toString(id), new LocationService.UploadCommand(null, 108.94, 34.341, 10, null, 1));
        call(driver, put("/api/driver/online"), Map.of("online", true), 200);
        assertTrue(candidates.find("XIAN", 108.94, 34.341, "ECONOMY").stream()
            .anyMatch(c -> c.driverId().equals(Long.toString(id))));
        call(driver, put("/api/driver/online"), Map.of("online", false), 200);
    }

    @Test
    void activeTripKeepsBindingAndUnpaidTripProtectsVehicleArchive() throws Exception {
        auth.bootstrapAdmin("trip_guard", PASSWORD);
        String admin = token("trip_guard"), plate = "陕B13659", cars = "/api/admin/vehicles";
        long driver = auth.register("busy_driver", PASSWORD, "DRIVER").id();
        long rider = auth.register("busy_rider", PASSWORD, "PASSENGER").id();
        String root = "/api/admin/drivers/" + driver;
        IdentityFixture.submit(db, driver, plate, "ECONOMY");
        eligibility.approveAndBind(driver, plate, "ECONOMY");
        db.update("""
            INSERT INTO ride_orders(passenger_id,driver_id,city,origin_name,destination_name,distance_km,amount,status)
            VALUES(?,?,'西安','东门','西门',2,10,'IN_PROGRESS')
            """, rider, driver);
        long order = db.queryForObject("SELECT id FROM ride_orders WHERE driver_id=?", Long.class, driver);
        db.update("INSERT INTO ride_parties(order_id,party,display_name,plate_no) VALUES(?,'DRIVER','司机',?)", order,
            plate);
        call(admin, put(root + "/disabled"), Map.of("disabled", true), 200);
        call(admin, delete(root + "/vehicle"), null, 409);
        call(admin, delete(cars).param("plate", plate).param("confirm", plate), null, 409);
        assertEquals(plate, eligibility.detail(driver).get("plateNo"));
        assertEquals("IN_PROGRESS",
            db.queryForObject("SELECT status FROM ride_orders WHERE id=?", String.class, order));
        db.update("UPDATE ride_orders SET status='PAYMENT_REQUESTED' WHERE id=?", order);
        call(admin, delete(root + "/vehicle"), null, 200);
        call(admin, delete(cars).param("plate", plate).param("confirm", plate), null, 409);
        db.update("UPDATE ride_orders SET status='PAID' WHERE id=?", order);
        call(admin, delete(cars).param("plate", plate).param("confirm", plate), null, 200);
        assertEquals(plate,
            db.queryForObject("SELECT plate_no FROM ride_parties WHERE order_id=?", String.class, order));
    }

    private String token(String name) {
        return "Bearer " + auth.login(name, PASSWORD).get("token");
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
