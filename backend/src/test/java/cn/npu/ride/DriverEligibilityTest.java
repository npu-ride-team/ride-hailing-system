package cn.npu.ride;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.dispatch.domain.service.CandidateFilter;
import com.rh.dispatch.domain.service.CitySettingService;
import com.rh.dispatch.domain.service.LocationService;
import com.rh.dispatch.domain.service.WorkStatusService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** T02、T12：审核、车辆、运营资格和工作状态分开验证。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:driver_eligibility;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.port=1"
})
@AutoConfigureMockMvc
class DriverEligibilityTest {
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    private static final String PASSWORD = "Test-car-only-753!";
    @Autowired AuthService auth;
    @Autowired DriverEligibilityService eligibility;
    @Autowired CitySettingService cities;
    @Autowired WorkStatusService work;
    @Autowired LocationService locations;
    @Autowired CandidateFilter candidates;
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;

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
        IdentityFixture.submit(db,id,"陕A12345","ECONOMY");
        call(admin, post(root + "/approve"), Map.of("plateNo", "无效", "vehicleType", "STANDARD"), 400);
        assertFalse(auth.find(id).approved());
        var approved = call(admin, post(root + "/approve"), null, 200);
        assertTrue(approved.path("approved").asBoolean());
        assertFalse(approved.path("eligible").asBoolean());
        assertFalse(approved.hasNonNull("plateNo"));
        assertThrows(BizException.class, () -> cities.setOperatingCities(Long.toString(id), List.of("XIAN"), null));
        call(driver, put("/api/driver/online"), Map.of("online", true), 403);
        assertEquals(ErrorCode.DRIVER_NOT_APPROVED, assertThrows(BizException.class,
                () -> work.goOnline(Long.toString(id), null)).errorCode());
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
        assertEquals(ErrorCode.DRIVER_DISABLED, assertThrows(BizException.class,
                () -> work.goOnline(Long.toString(id), null)).errorCode());
        call(driver, put("/api/driver/online"), Map.of("online", true), 403);
        assertTrue(call(admin, put(root + "/disabled"), Map.of("disabled", false), 200).get("eligible").asBoolean());
        assertFalse(call(admin, delete(vehicle), null, 200).get("eligible").asBoolean());
        long another = auth.register("next_driver", PASSWORD, "DRIVER").id();
        IdentityFixture.submit(db,another,"陕A12345","ECONOMY");
        eligibility.approveAndBind(another, "陕A12345", "ECONOMY");
        call(admin, put(vehicle), car, 409);
        call(admin, post("/api/admin/vehicles"), Map.of("plateNo","京BD12345","vehicleType","PREMIUM",
                "cityCode","XIAN","brand","品牌","model","车型","color","白色"),200);
        call(admin, put(vehicle), Map.of("plateNo", "京BD12345", "vehicleType", "PREMIUM"), 200);
        assertTrue(Boolean.TRUE.equals(eligibility.detail(id).get("eligible")));
    }

    @Test
    void concurrentClaimsForSamePlateApproveOnlyOneDriver() throws Exception {
        var a = auth.register("vehicle_a", PASSWORD, "DRIVER");
        var b = auth.register("vehicle_b", PASSWORD, "DRIVER");
        IdentityFixture.submit(db,a.id(),"陕U45678","STANDARD");
        IdentityFixture.submit(db,b.id(),"陕U45678","STANDARD");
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
        db.update("INSERT INTO fare_rules(city_code,vehicle_type,version,base_amount,included_km,per_km,per_minute) VALUES('XIAN','STANDARD',1,10,2,2,1)");
        IdentityFixture.submit(db,user.id(),"陕E12345","STANDARD");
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

    private String token(String name) {
        return "Bearer " + auth.login(name, PASSWORD).get("token");
    }

    private JsonNode call(String token, MockHttpServletRequestBuilder request, Object body, int expected) throws Exception {
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body));
        var response = http.perform(request.header("Authorization", token))
                .andExpect(status().is(expected)).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray());
    }
}
