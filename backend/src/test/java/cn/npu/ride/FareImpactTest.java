package cn.npu.ride;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    properties = "spring.datasource.url=jdbc:h2:mem:fare_impact;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@Transactional
@AutoConfigureMockMvc
class FareImpactTest extends CachedRouteFixture {
    @Autowired
    JdbcTemplate db;
    @Autowired
    MockMvc mvc;
    @Autowired
    AuthService auth;
    @Autowired
    PricingService pricing;
    @Autowired
    OrderService orders;
    @Autowired
    FinanceService money;
    @Autowired
    SplitService splits;
    private static final String PASSWORD = "test-impact-password";
    private static final String URL = "/api/pricing/impact";
    private static final String BODY = """
        {"limit":100,"rule":{"cityCode":"IMPACT","vehicleType":"STANDARD",
         "baseAmount":12,"includedKm":3,"perKm":1,"perMinute":0}}
        """;

    @Test
    void simulatesActualDistanceAndLockedShareWithoutChangingBilling() throws Exception {
        var passenger = auth.register("impact_rider", PASSWORD, "PASSENGER");
        var driver = auth.register("impact_driver", PASSWORD, "DRIVER");
        auth.bootstrapAdmin("impact_admin", PASSWORD);
        var admin = auth.find(db.queryForObject("SELECT id FROM ride_users WHERE username='impact_admin'", Long.class));
        var token = "Bearer " + auth.login(admin.username(), PASSWORD).get("token");
        var riderToken = "Bearer " + auth.login(passenger.username(), PASSWORD).get("token");
        pricing.city("IMPACT", "西安试算城", true);
        pricing.rule("IMPACT", "STANDARD", BigDecimal.TEN, BigDecimal.valueOf(3), BigDecimal.TWO, BigDecimal.ZERO);
        mvc.perform(post(URL).header("Authorization", riderToken).contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isForbidden());
        mvc.perform(post(URL).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
            .content(BODY.replace("100", "501"))).andExpect(status().isBadRequest());
        mvc.perform(post(URL).header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isOk()).andExpect(jsonPath("$.count").value(0));
        for (int km : new int[] {3, 5, 7}) {
            splits.saveRate(admin, "IMPACT", "STANDARD", BigDecimal.valueOf(km == 7 ? 50 : 20), PASSWORD);
            var quote = pricing.quote(passenger.id(), "IMPACT", "STANDARD", cacheRoute(5000, 600),
                BigDecimal.valueOf(5), BigDecimal.TEN, null).get("id").toString();
            long id = ((Number)orders.createQuoted(passenger, quote, "学校", "车站", quote).get("id")).longValue();
            db.update("UPDATE ride_orders SET driver_id=?,status='FINISHED' WHERE id=?", driver.id(), id);
            pricing.settleAndRequest(driver, id, BigDecimal.valueOf(km), BigDecimal.TEN);
            money.pay(passenger, id, "payment" + km, "WECHAT", "SUCCESS");
        }
        splits.saveRate(admin, "IMPACT", "STANDARD", BigDecimal.ZERO, PASSWORD);
        mvc.perform(post(URL).header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isOk()).andExpect(jsonPath("$.count").value(3)).andExpect(jsonPath("$.higher").value(1))
            .andExpect(jsonPath("$.same").value(1)).andExpect(jsonPath("$.lower").value(1))
            .andExpect(jsonPath("$.historical.passenger").value(42.0))
            .andExpect(jsonPath("$.historical.platform").value(13.8))
            .andExpect(jsonPath("$.proposed.platform").value(13.2))
            .andExpect(jsonPath("$.proposed.driver").value(28.8));
        mvc.perform(post(URL).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
            .content(BODY.replace("100", "1"))).andExpect(jsonPath("$.count").value(1))
            .andExpect(jsonPath("$.proposed.passenger").value(16.0));
        mvc.perform(post(URL).header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
            .content(BODY.replace("STANDARD", "PREMIUM"))).andExpect(jsonPath("$.count").value(0));
        assertEquals(1, pricing.rules("IMPACT").size());
        assertEquals(3, db.queryForObject("SELECT COUNT(*) FROM fare_bills", Integer.class));
        assertEquals(new BigDecimal("42.00"),
            db.queryForObject("SELECT SUM(amount) FROM fare_bills", BigDecimal.class));
        assertEquals(new BigDecimal("28.20"),
            db.queryForObject("SELECT SUM(driver_amount) FROM money_payment_splits", BigDecimal.class));
    }
}
