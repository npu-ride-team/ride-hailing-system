package cn.npu.ride;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    properties = "spring.datasource.url=jdbc:h2:mem:checkout_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class FinanceCheckoutTest extends CachedRouteFixture {
    @Autowired
    DriverEligibilityService eligibility;
    private static final String PASSWORD = "demo-password-123";
    @Autowired
    MockMvc http;
    @Autowired
    FinanceService money;
    @Autowired
    PricingService pricing;
    @Autowired
    OrderService orders;
    @Autowired
    AuthService auth;
    @Autowired
    JdbcTemplate db;
    private AuthService.User passenger, driver, admin;
    private long orderId;
    private String quoteId;

    @BeforeEach
    void completedTrip() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        passenger = auth.register("rider_" + suffix, PASSWORD, "PASSENGER");
        driver = auth.register("driver_" + suffix, PASSWORD, "DRIVER");
        IdentityFixture.submit(db, driver.id(), "陕B" + String.format("%05d", driver.id()), "STANDARD");
        eligibility.approveAndBind(driver.id(), "陕B" + String.format("%05d", driver.id()), "STANDARD");
        driver = auth.find(driver.id());
        auth.bootstrapAdmin("checkout_admin", PASSWORD);
        admin = auth.find(db.queryForObject("SELECT id FROM ride_users WHERE username='checkout_admin'", Long.class));
        pricing.city("PAYLAB", "西安支付测试城", true);
        pricing.rule("PAYLAB", "STANDARD", n("10"), n("3"), n("2"), n("0.5"));
        var quote =
            (Map<?, ?>)pricing.quote(passenger.id(), "PAYLAB", "STANDARD", cacheRoute(5000, 600), n("5"), n("10"));
        quoteId = (String)quote.get("id");
        orderId = ((Number)orders.createQuoted(passenger, quoteId, "学校", "车站", quoteId).get("id")).longValue();
        // 本组测试从已结束但未结算的订单开始，模拟报价 19 元，实际应付 28 元。
        db.update("UPDATE ride_orders SET driver_id=?,status='FINISHED' WHERE id=?", driver.id(), orderId);
    }

    private static BigDecimal n(String value) {
        return new BigDecimal(value);
    }

    private String token(AuthService.User user) {
        return "Bearer " + auth.login(user.username(), PASSWORD).get("token");
    }

    private void collect() {
        pricing.settle(driver, orderId, quoteId, n("7"), n("20"));
        orders.action(driver, orderId, "request-payment");
    }

    private void assertWallet(AuthService.User user, String expected) {
        var wallet = (Map<?, ?>)money.wallet(user);
        var summary = (Map<?, ?>)money.summary(user);
        assertEquals(n(expected), wallet.get("balance"));
        // 空流水的 SQL COALESCE 返回 0，有流水时返回 0.00。按金额核对，不比较显示精度。
        assertEquals(0, n(expected).compareTo((BigDecimal)summary.get("ledger_balance")));
    }

    @Test
    void checkoutRequiresOwnershipAndFinalBillAndReflectsPaymentPreference() throws Exception {
        String checkout = "/api/finance/orders/" + orderId + "/checkout";
        String bearer = token(passenger);
        String other = token(auth.register("outside_rider", PASSWORD, "PASSENGER"));
        http.perform(get(checkout).header("Authorization", other)).andExpect(status().isForbidden());
        http.perform(get(checkout).header("Authorization", bearer)).andExpect(status().isConflict());
        pricing.settle(driver, orderId, quoteId, n("7"), n("20"));
        http.perform(get(checkout).header("Authorization", bearer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.amount").value(28.0)).andExpect(jsonPath("$.canPay").value(false));
        assertThrows(ApiError.Failure.class, () -> money.pay(passenger, orderId, "early", "WECHAT", "SUCCESS"));
        orders.action(driver, orderId, "request-payment");
        assertFalse(money.checkout(driver, orderId).canPay());
        assertTrue(money.checkout(passenger, orderId).canPay());
        http.perform(put("/api/finance/preference").header("Authorization", bearer).contentType("application/json")
            .content("{\"channel\":\"WECHAT\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.default_channel").value("WECHAT"));
        http.perform(get("/api/finance/wallet").header("Authorization", bearer))
            .andExpect(jsonPath("$.default_channel").value("WECHAT"));
        assertThrows(ApiError.Failure.class, () -> money.preference(driver, "ALIPAY"));
    }

    @Test
    void failedAndUnknownDoNotCreateIncomeAndSuccessfulReplayRepairsOrderOnly() {
        collect();
        money.pay(passenger, orderId, "failed", "ALIPAY", "FAILURE");
        assertTrue(money.checkout(passenger, orderId).canPay());
        money.pay(passenger, orderId, "unknown", "WECHAT", "UNKNOWN");
        var unknown = money.checkout(passenger, orderId);
        assertEquals("UNKNOWN", unknown.status());
        assertFalse(unknown.canPay());
        assertThrows(ApiError.Failure.class, () -> money.resolve(driver, unknown.paymentId(), true, PASSWORD));
        assertWallet(driver, "0.00");
        money.resolve(admin, unknown.paymentId(), false, PASSWORD);
        assertTrue(money.checkout(passenger, orderId).canPay());
        money.pay(passenger, orderId, "retry", "WECHAT", "SUCCESS");
        assertFalse(money.checkout(passenger, orderId).canPay());
        // 模拟历史系统留下的资金已成功、订单确认缺失的记录。
        db.update("UPDATE ride_orders SET status='PAYMENT_REQUESTED' WHERE id=?", orderId);
        money.pay(passenger, orderId, "retry", "WECHAT", "SUCCESS");
        assertEquals("PAID", orders.detail(driver, orderId).get("status"));
        assertWallet(driver, "22.40");
        assertEquals(1,
            db.queryForObject("SELECT COUNT(*) FROM money_ledger WHERE owner_id=?", Integer.class, driver.id()));
    }

    @Test
    void mismatchedBillCannotChargePassenger() {
        collect();
        db.update("UPDATE ride_orders SET amount=0 WHERE id=?", orderId);
        assertThrows(ApiError.Failure.class, () -> money.checkout(passenger, orderId));
        assertThrows(ApiError.Failure.class, () -> money.pay(passenger, orderId, "fee", "ALIPAY", "SUCCESS"));
        assertWallet(driver, "0.00");
        assertEquals(0,
            db.queryForObject("SELECT COUNT(*) FROM money_payments WHERE order_id=?", Integer.class, orderId));
    }

    @Test
    void withdrawalsRequireVerifiedBindingAndPreserveExistingApplication() throws Exception {
        collect();
        money.pay(passenger, orderId, "pay", "WECHAT", "SUCCESS");
        assertThrows(ApiError.Failure.class, () -> money.withdraw(driver, n("3"), "DEMO", "key", PASSWORD));
        assertThrows(ApiError.Failure.class, () -> money.bindPayoutAccount(passenger, "DEMO", PASSWORD));
        assertThrows(ApiError.Failure.class, () -> money.bindPayoutAccount(driver, "DEMO", "invalid"));
        String bearer = token(driver);
        http.perform(put("/api/finance/payout-account").header("Authorization", bearer).contentType("application/json")
            .content("""
                {"accountLabel":"  DEMO  ","password":"%s"}
                """.formatted(PASSWORD))).andExpect(status().isOk())
            .andExpect(jsonPath("$.accountLabel").value("DEMO"));
        http.perform(get("/api/finance/payout-account").header("Authorization", bearer))
            .andExpect(jsonPath("$.accountLabel").value("DEMO"));
        assertThrows(ApiError.Failure.class, () -> money.withdraw(driver, n("3"), "OTHER", "key", PASSWORD));
        assertWallet(driver, "22.40");
        var paid = money.withdraw(driver, n("3"), "DEMO", "key", PASSWORD);
        money.bindPayoutAccount(driver, "NEW", PASSWORD);
        assertEquals(paid, money.withdraw(driver, n("3"), "DEMO", "key", PASSWORD));
        assertThrows(ApiError.Failure.class, () -> money.withdraw(driver, n("3"), "DEMO", "new-key", PASSWORD));
        assertWallet(driver, "19.40");
    }

    @Test
    void concurrentRefundsCannotExceedPaymentEvenWhenDriverHasExtraFunds() throws Exception {
        collect();
        money.topup(admin, passenger.id(), n("30"), "seed", PASSWORD);
        money.topup(admin, driver.id(), n("30"), "extra", PASSWORD);
        money.pay(passenger, orderId, "paid", "BALANCE", "SUCCESS");
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = pool.submit(() -> refund(start, "r1"));
            Future<Boolean> second = pool.submit(() -> refund(start, "r2"));
            start.countDown();
            assertNotEquals(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        var bill = money.checkout(admin, orderId);
        assertEquals(n("20.00"), bill.refunded());
        assertEquals(n("8.00"), bill.refundable());
        assertWallet(passenger, "22.00");
        assertWallet(driver, "36.40");
    }

    private boolean refund(CountDownLatch start, String key) throws InterruptedException {
        start.await();
        try {
            money.refund(admin, orderId, n("20"), key, "部分退款", PASSWORD);
            return true;
        } catch (ApiError.Failure refused) {
            assertEquals("退款超过剩余可退金额", refused.getMessage());
            return false;
        }
    }
}
