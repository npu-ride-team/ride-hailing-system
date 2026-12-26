package cn.npu.ride;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import com.rh.common.time.Times;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:split_reports;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.port=1"})
@AutoConfigureMockMvc
@Transactional
class FinanceOverviewTest extends CachedRouteFixture {
    private static final String PASSWORD = "test-only-report-121";
    private static final String BASE = "/api/finance/";
    @Autowired
    MockMvc http;
    @Autowired
    AuthService auth;
    @Autowired
    PricingService pricing;
    @Autowired
    FinanceService finance;
    @Autowired
    OrderService orders;
    @Autowired
    JdbcTemplate db;
    @Autowired
    Clock clock;
    private AuthService.User rider, driver, admin;
    private String operator, personal;
    private long order;

    private String login(AuthService.User user) {
        return "Bearer " + auth.login(user.username(), PASSWORD).get("token");
    }

    @BeforeEach
    void setup() {
        driver = auth.register("split_driver", PASSWORD, "DRIVER");
        rider = auth.register("split_passenger", PASSWORD, "PASSENGER");
        auth.bootstrapAdmin("split_admin", PASSWORD);
        admin = auth.find(db.queryForObject("SELECT id FROM ride_users WHERE username='split_admin'", Long.class));
        operator = login(admin);
        personal = login(driver);
        pricing.city("XIAN", "西安", true);
        pricing.rule("XIAN", "ECONOMY", BigDecimal.TEN, BigDecimal.ONE, new BigDecimal("2"), BigDecimal.ZERO);
        var q = (Map<?, ?>)pricing.quote(rider.id(), "XIAN", "ECONOMY", cacheRoute(5000, 600), new BigDecimal("5"),
            BigDecimal.TEN);
        String quoteId = q.get("id").toString();
        order = ((Number)orders.createQuoted(rider, quoteId, "学校", "车站", quoteId).get("id")).longValue();
        db.update("UPDATE ride_orders SET driver_id=?,status='FINISHED' WHERE id=?", driver.id(), order);
        pricing.settleAndRequest(driver, order, new BigDecimal("5"), BigDecimal.TEN);
    }

    @Test
    void adminAndDriverSeeConsistentSplitsWithoutLeakingPayments() throws Exception {
        var unknown = (Map<?, ?>)finance.pay(rider, order, "key", "WECHAT", "UNKNOWN");
        String id = unknown.get("id").toString();
        http.perform(get(BASE + "overview").header("Authorization", personal)).andExpect(status().isForbidden());
        http.perform(get(BASE + "tasks?kind=PAYMENT").header("Authorization", operator))
            .andExpect(jsonPath("$.items[0].status").value("UNKNOWN")).andExpect(jsonPath("$.items[0].id").value(id));
        http.perform(get(BASE + "overview").header("Authorization", operator)).andExpect(status().isOk())
            .andExpect(jsonPath("$.pending.payments.total").value(1)).andExpect(jsonPath("$.total.paid").value(0));
        finance.resolve(admin, id, true, PASSWORD);
        finance.refund(admin, order, new BigDecimal("3.03"), "refund1", "部分退款", PASSWORD);
        finance.refund(admin, order, new BigDecimal("0.03"), "refund2", "找零", PASSWORD);
        http.perform(get(BASE + "splits?orderId=" + order).header("Authorization", login(rider)))
            .andExpect(status().isForbidden());
        var other = auth.register("other_driver", PASSWORD, "DRIVER");
        http.perform(get(BASE + "splits?orderId=" + order).header("Authorization", login(other)))
            .andExpect(jsonPath("$.total").value(0));
        http.perform(get(BASE + "splits?orderId=" + order).header("Authorization", personal)).andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].platform_rate").value(20))
            .andExpect(jsonPath("$.items[0].platform_amount").value(3.6))
            .andExpect(jsonPath("$.items[0].driver_amount").value(14.4))
            .andExpect(jsonPath("$.items[0].platform_refund").value(0.61))
            .andExpect(jsonPath("$.items[0].driver_refund").value(2.45))
            .andExpect(jsonPath("$.items[0].driver_net").value(11.95))
            .andExpect(jsonPath("$.items[0].payment_id").doesNotExist())
            .andExpect(jsonPath("$.items[0].passenger_name").doesNotExist())
            .andExpect(jsonPath("$.items[0].channel").doesNotExist());
        http.perform(get(BASE + "splits?size=101").header("Authorization", operator))
            .andExpect(status().isBadRequest());
        http.perform(get(BASE + "splits").param("city", "西安").header("Authorization", operator))
            .andExpect(jsonPath("$.items[0].payment_id").value(id))
            .andExpect(jsonPath("$.items[0].platform_net").value(2.99));
        db.update("UPDATE money_ledger SET created_at=? WHERE reference_id=? AND kind='INCOME'",
            Timestamp.from(Times.startOfDay(Times.today(clock)).minusSeconds(1)), id);
        http.perform(get(BASE + "overview").header("Authorization", operator))
            .andExpect(jsonPath("$.pending.payments.total").value(0))
            .andExpect(jsonPath("$.total.payment_count").value(1))
            .andExpect(jsonPath("$.total.platform_net").value(2.99))
            .andExpect(jsonPath("$.total.driver_net").value(11.95)).andExpect(jsonPath("$.cities[0].city").value("西安"))
            .andExpect(jsonPath("$.cities[0].refunded").value(3.06))
            .andExpect(jsonPath("$.daily[5].platform_net").value(3.6))
            .andExpect(jsonPath("$.today.platform_net").value(-0.61))
            .andExpect(jsonPath("$.orders[0].payment_id").value(id));
        http.perform(get(BASE + "reports/daily?days=2").header("Authorization", operator))
            .andExpect(jsonPath("$[0].platformFen").value(360)).andExpect(jsonPath("$[1].driverRefundFen").value(245));
        http.perform(get(BASE + "reconciliation").header("Authorization", operator))
            .andExpect(jsonPath("$.total").value(0));
        db.update("UPDATE money_payment_splits SET platform_amount=3.59 WHERE payment_id=?", id);
        http.perform(get(BASE + "reconciliation?kind=PAYMENT").header("Authorization", operator))
            .andExpect(jsonPath("$.items[0].issue").value("支付分账不符"));
    }

    @Test
    void legacyAndPendingAmountsStaySeparate() throws Exception {
        db.update("DELETE FROM money_order_splits WHERE order_id=?", order);
        finance.pay(rider, order, "key", "ALIPAY", "SUCCESS");
        db.update("DELETE FROM money_payment_splits");
        finance.bindPayoutAccount(driver, "测试账户", PASSWORD);
        finance.withdraw(driver, new BigDecimal("18"), "测试账户", "hold", PASSWORD);
        finance.refund(admin, order, BigDecimal.TEN, "refund", "余额不足", PASSWORD);
        http.perform(get(BASE + "overview").header("Authorization", operator)).andExpect(status().isOk())
            .andExpect(jsonPath("$.total.platform_net").value(0)).andExpect(jsonPath("$.total.driver_net").value(18))
            .andExpect(jsonPath("$.total.refunded").value(0))
            .andExpect(jsonPath("$.orders[0].pending_refund").value(10))
            .andExpect(jsonPath("$.pending.withdrawals.total").value(1))
            .andExpect(jsonPath("$.pending.refunds.items[0].amount").value(10));
        http.perform(get(BASE + "tasks?kind=REFUND").header("Authorization", personal))
            .andExpect(status().isForbidden());
    }
}
