package cn.npu.ride;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:http_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
class HttpContractTest {
    @Autowired
    MockMvc http;
    @Autowired
    AuthService auth;
    @Autowired
    OrderService orders;
    @Autowired
    PricingService pricing;
    @Autowired
    org.springframework.context.ApplicationContext context;

    @Test
    void healthDoesNotAdvertiseAnUnreadyService() throws Exception {
        usingReadiness(org.springframework.boot.availability.ReadinessState.REFUSING_TRAFFIC);
        try {
            http.perform(get("/api/health")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("NOT_READY"));
        } finally {
            usingReadiness(org.springframework.boot.availability.ReadinessState.ACCEPTING_TRAFFIC);
        }
        http.perform(get("/api/health")).andExpect(status().isOk());
    }

    private void usingReadiness(org.springframework.boot.availability.ReadinessState state) {
        org.springframework.boot.availability.AvailabilityChangeEvent.publish(context, state);
    }

    @Test
    void manualAndSyntheticEndpointsCannotCreateOrdersOrBypassPayment() throws Exception {
        var user = auth.register("legacy_pax", "test-pass-123", "PASSENGER");
        String token = "Bearer " + auth.login("legacy_pax", "test-pass-123").get("token");
        var quote = (java.util.Map<?, ?>)pricing.quote(user.id(), "XIAN", "ECONOMY", "missing-route",
            java.math.BigDecimal.TEN, java.math.BigDecimal.TEN);
        http.perform(
            post("/api/orders").header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content("""
                {"city":"西安","origin":"学校","destination":"车站","distanceKm":5}
                """)).andExpect(status().is4xxClientError());
        http.perform(post("/api/quoted-orders").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"quoteId":"%s","origin":"学校","destination":"车站"}
                """.formatted(quote.get("id")))).andExpect(status().is4xxClientError());
        http.perform(post("/api/passenger/orders").header("Authorization", token)
            .contentType(MediaType.APPLICATION_JSON).content("""
                {"cityCode":"XIAN","originLng":108.94,"originLat":34.34,"destLng":108.94,"destLat":34.35}
                """)).andExpect(status().is4xxClientError());
        http.perform(get("/api/fare/estimate?distanceKm=5").header("Authorization", token))
            .andExpect(status().isNotFound());
        http.perform(get("/api/order/demo-route").header("Authorization", token)).andExpect(status().isNotFound());
        http.perform(
            post("/api/order/quote").header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content("""
                {"routeId":"demo-xian-01","cityCode":"XIAN","carType":"ECONOMY"}
                """)).andExpect(status().is4xxClientError());
        http.perform(post("/api/order/add").header("Authorization", token).header("Idempotency-Key", "legacy-order")
            .contentType(MediaType.APPLICATION_JSON).content("""
                {"quoteId":"%s","routeId":"missing-route","carType":"ECONOMY","originAddress":"学校","destAddress":"车站"}
                """.formatted(quote.get("id")))).andExpect(status().is4xxClientError());
        org.junit.jupiter.api.Assertions.assertTrue(orders.list(user).isEmpty());
        http.perform(post("/api/orders/1/pay").header("Authorization", token)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.message").value("请在支付与钱包中核对账单后支付"));
    }

    @Test
    void noDriverShortcutsAreExposed() throws Exception {
        var user = auth.register("real_driver", "test-pass-123", "DRIVER");
        String token = "Bearer " + auth.login(user.username(), "test-pass-123").get("token");
        for (String path : new String[] {"/api/integration/demo-driver", "/api/driver/local-pickup", "/__mock__/order",
            "/__mock__/orders/1/pay"}) {
            http.perform(
                post(path).header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        }
        org.junit.jupiter.api.Assertions.assertFalse(auth.find(user.id()).approved());
    }

    @Test
    void healthAndAnonymousProtection() throws Exception {
        http.perform(get("/api/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        http.perform(get("/api/orders")).andExpect(status().isUnauthorized());
        http.perform(get("/")).andExpect(status().isOk());
    }

    @Test
    void registrationRejectsPrivilegeEscalationAndBadInput() throws Exception {
        http.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content("{\"username\":\"eviladmin\",\"password\":\"long-password\",\"role\":\"ADMIN\"}"))
            .andExpect(status().isBadRequest());
        http.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
            .content("{\"username\":\"a\",\"password\":\"x\",\"role\":\"DRIVER\"}")).andExpect(status().isBadRequest());
        http.perform(post("/api/orders").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().is4xxClientError());
    }
}
