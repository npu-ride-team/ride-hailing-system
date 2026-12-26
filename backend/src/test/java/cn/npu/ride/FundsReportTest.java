package cn.npu.ride;

import com.rh.common.time.Times;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:funds_report;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.port=1"
})
@AutoConfigureMockMvc
class FundsReportTest extends CachedRouteFixture {
    private static final String PASSWORD = "test-only-report-121";
    @Autowired MockMvc http;
    @Autowired AuthService auth;
    @Autowired PricingService pricing;
    @Autowired FinanceService finance;
    @Autowired OrderService orders;
    @Autowired JdbcTemplate db;
    @Autowired Clock clock;
    private AuthService.User rider, driver;
    private long order;
    private String trip;

    String bearer(AuthService.User user) {
        return "Bearer " + auth.login(user.username(), PASSWORD).get("token");
    }

    @BeforeEach
    void setup() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        driver = auth.register("driver_" + suffix, PASSWORD, "DRIVER");
        rider = auth.register("pax_" + suffix, PASSWORD, "PASSENGER");
        String city = "C" + suffix.toUpperCase();
        pricing.city(city, "西安测试" + suffix, true);
        pricing.rule(city, "ECONOMY", BigDecimal.TEN, BigDecimal.ONE,
                new BigDecimal("1.55"), new BigDecimal("0.55"));
        var q = (Map<?, ?>) pricing.quote(rider.id(), city, "ECONOMY", cacheRoute(2030, 62),
                new BigDecimal("2.03"), new BigDecimal("1.03"));
        order = ((Number) orders.createQuoted(rider, (String) q.get("id"), "学校", "车站", q.get("id").toString()).get("id")).longValue();
        db.update("UPDATE ride_orders SET driver_id=?, status='FINISHED' WHERE id=?", driver.id(), order);
        trip = "/api/finance/orders/" + order;
    }

    @Test
    void originalRateAndRoundingArePreservedAndPrivate() throws Exception {
        String path = trip + "/explanation";
        String token = bearer(rider);
        http.perform(get(path)).andExpect(status().isUnauthorized());
        http.perform(get(path).header("Authorization", token)).andExpect(status().isConflict());
        pricing.settleAndRequest(driver, order, BigDecimal.TEN, BigDecimal.TEN);
        // 10 + 1.5965 + 0.5665 只在合计时舍入，账单分项仍须精确相加。
        http.perform(get(path).header("Authorization", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.quote.amountFen").value(1216))
                .andExpect(jsonPath("$.quote.distanceFen").value(160))
                .andExpect(jsonPath("$.quote.timeFen").value(56))
                .andExpect(jsonPath("$.bill.amountFen").value(2945))
                .andExpect(jsonPath("$.change.amountFen").value(1729))
                .andExpect(jsonPath("$.bill.ruleVersion").value(1));
        var other = auth.register("report_other", PASSWORD, "PASSENGER");
        http.perform(get(path).header("Authorization", bearer(other))).andExpect(status().isNotFound());
    }

    @Test
    void correctionsAppearSeparatelyAndRequireAnAuditTrail() throws Exception {
        pricing.settleAndRequest(driver, order, BigDecimal.TEN, BigDecimal.TEN);
        var path = trip + "/explanation";
        var token = bearer(rider);
        db.update("UPDATE fare_bills SET amount=27 WHERE order_id=?", order);
        db.update("UPDATE ride_orders SET amount=27 WHERE id=?", order);
        http.perform(get(path).header("Authorization", token)).andExpect(status().isConflict());
        db.update("""
                INSERT INTO ride_cases(order_id,submitter,category,note,state,previous_amount,revised_amount,closed_at)
                VALUES (?,?,'BILL','更正账单','CORRECTED',29.45,27,CURRENT_TIMESTAMP)
                """, order, rider.id());
        http.perform(get(path).header("Authorization", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.bill.amountFen").value(2700))
                .andExpect(jsonPath("$.bill.timeFen").value(550))
                .andExpect(jsonPath("$.change.adjustmentFen").value(-245));
    }

    @Test
    void reportsFollowLedgerDatesAndIgnorePendingPayments() throws Exception {
        pricing.settleAndRequest(driver, order, BigDecimal.TEN, BigDecimal.TEN);
        auth.bootstrapAdmin("report_admin", PASSWORD);
        var admin = auth.find(db.queryForObject("SELECT id FROM ride_users WHERE username='report_admin'", Long.class));
        var outsider = auth.register("driver_not_assigned", PASSWORD, "DRIVER");
        String personal = bearer(driver), operator = bearer(admin), another = bearer(outsider), owner = bearer(rider);
        String report = "/api/finance/reports/daily?days=2";
        http.perform(get(report).header("Authorization", owner)).andExpect(status().isForbidden());
        http.perform(get("/api/finance/reports/daily?days=32").header("Authorization", operator))
                .andExpect(status().isBadRequest());

        finance.pay(rider, order, "funds_unknown", "WECHAT", "UNKNOWN");
        String id = finance.checkout(rider, order).paymentId();
        String receipt = trip + "/payments/" + id + "/receipt";
        http.perform(get(receipt).header("Authorization", owner)).andExpect(status().isNotFound());
        finance.resolve(admin, id, true, PASSWORD);
        http.perform(get(receipt).header("Authorization", another)).andExpect(status().isNotFound());
        http.perform(get(receipt).header("Authorization", personal)).andExpect(status().isForbidden());
        for (String token : new String[]{owner, operator}) {
            http.perform(get(receipt).header("Authorization", token)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(id)).andExpect(jsonPath("$.channel").value("WECHAT"))
                    .andExpect(jsonPath("$.amountFen").value(2945)).andExpect(jsonPath("$.paidAt").isString());
            http.perform(get(trip + "/checkout").header("Authorization", token))
                    .andExpect(jsonPath("$.paymentId").value(id)).andExpect(jsonPath("$.channel").value("WECHAT"));
        }
        finance.refund(admin, order, new BigDecimal("3.20"), "refund-key", "测试退款", PASSWORD);
        http.perform(get(trip + "/checkout").header("Authorization", personal)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS")).andExpect(jsonPath("$.amount").value(29.45))
                .andExpect(jsonPath("$.refunded").value(3.2)).andExpect(jsonPath("$.channel").doesNotExist())
                .andExpect(jsonPath("$.paymentId").doesNotExist());
        http.perform(get(trip + "/payments").header("Authorization", personal)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("SUCCESS")).andExpect(jsonPath("$[0].id").doesNotExist())
                .andExpect(jsonPath("$[0].channel").doesNotExist()).andExpect(jsonPath("$[0].request_key").doesNotExist());
        http.perform(get(trip + "/refunds").header("Authorization", personal)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].amount").value(3.2)).andExpect(jsonPath("$[0].payment_id").doesNotExist());
        http.perform(get("/api/finance/ledger").header("Authorization", personal)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].reference_id", startsWith("流水 #")))
                .andExpect(jsonPath("$[1].reference_id", startsWith("流水 #")));
        db.update("UPDATE money_ledger SET created_at=? WHERE kind='INCOME' AND reference_id=?",
                Timestamp.from(Times.startOfDay(Times.today(clock)).minusSeconds(1)), id);
        for (String token : new String[]{operator, personal}) {
            http.perform(get(report).header("Authorization", token)).andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].incomeFen").value(token.equals(operator) ? 2945 : 2356))
                    .andExpect(jsonPath("$[0].paymentCount").value(1))
                    .andExpect(jsonPath("$[1].incomeFen").value(0))
                    .andExpect(jsonPath("$[1].refundedFen").value(token.equals(operator) ? 320 : 256));
        }
        http.perform(get(report).header("Authorization", another)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].incomeFen").value(0)).andExpect(jsonPath("$[1].refundCount").value(0));
    }
}
