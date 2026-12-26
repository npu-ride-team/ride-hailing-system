package cn.npu.ride;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:split_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "ride.finance.recovery-ms=3600000"})
@Transactional
class SplitServiceTest extends CachedRouteFixture {
    private static final String PASSWORD = "test-split-password";
    @Autowired
    JdbcTemplate db;
    @Autowired
    AuthService auth;
    @Autowired
    PricingService pricing;
    @Autowired
    OrderService orders;
    @Autowired
    SplitService splits;
    @Autowired
    FinanceService money;
    @Autowired
    WorkspaceController workspace;
    private AuthService.User rider, driver, admin;
    private long order;

    private static BigDecimal n(String text) {
        return new BigDecimal(text);
    }

    private static String id(Object row) {
        return (String)((Map<?, ?>)row).get("id");
    }

    @BeforeEach
    void prepare() {
        rider = auth.register("split_rider", PASSWORD, "PASSENGER");
        driver = auth.register("split_driver", PASSWORD, "DRIVER");
        auth.bootstrapAdmin("split_admin", PASSWORD);
        admin = auth.find(db.queryForObject("SELECT id FROM ride_users WHERE username='split_admin'", Long.class));
        pricing.city("SPLIT", "西安分账测试城", true);
        pricing.rule("SPLIT", "STANDARD", n("10"), n("3"), n("2"), n("0"));
    }

    private void prepareBill() {
        String quote = id(pricing.quote(rider.id(), "SPLIT", "STANDARD", cacheRoute(5000, 600), n("5"), n("10")));
        order = ((Number)orders.createQuoted(rider, quote, "学校", "车站", quote).get("id")).longValue();
        db.update("UPDATE ride_orders SET driver_id=?,status='FINISHED' WHERE id=?", driver.id(), order);
        // 报价 14 元，结算为 18 元。分账必须使用最终结算金额。
        pricing.settle(driver, order, quote, n("7"), n("20"));
        orders.action(driver, order, "request-payment");
    }

    private void rate(String value) {
        splits.saveRate(admin, "SPLIT", "STANDARD", n(value), PASSWORD);
    }

    private BigDecimal balance(AuthService.User user) {
        return (BigDecimal)((Map<?, ?>)money.wallet(user)).get("balance");
    }

    private String refund(String amount, String key) {
        return id(money.refund(admin, order, n(amount), key, "演示退款", PASSWORD));
    }

    private BigDecimal amount(String sql, Object... args) {
        return db.queryForObject(sql, BigDecimal.class, args);
    }

    @Test
    void defaultRateIsFixedAtBookingAndPassengerPaysFullBillOnce() {
        assertTrue(splits.rates(admin, "SPLIT").stream()
            .allMatch(r -> !r.configured() && n("20.00").equals(r.platformRate())));
        prepareBill();
        rate("27.36");
        assertEquals(1, splits.rates(admin, "SPLIT").stream().filter(SplitService.Rate::configured).count());
        money.topup(admin, rider.id(), n("20"), "seed", PASSWORD);
        String payment = id(money.pay(rider, order, "pay", "BALANCE", "SUCCESS"));
        assertEquals(payment, id(money.pay(rider, order, "pay", "BALANCE", "SUCCESS")));
        assertEquals(n("2.00"), balance(rider));
        assertEquals(n("14.40"), balance(driver));
        assertEquals(n("3.60"), amount("SELECT platform_amount FROM money_payment_splits WHERE payment_id=?", payment));
        String partial = refund("1.03", "first");
        assertEquals(partial, refund("1.03", "first"));
        assertEquals(n("0.21"), amount("SELECT platform_amount FROM money_refund_splits WHERE refund_id=?", partial));
        assertEquals(n("13.58"), balance(driver));
        assertEquals(n("3.03"), balance(rider));
        refund("16.97", "final");
        assertEquals(n("0.00"), balance(driver));
        assertEquals(n("20.00"), balance(rider));
        assertThrows(ApiError.Failure.class, () -> refund("0.01", "over"));
    }

    @Autowired
    OperationsAnalytics analytics;

    @Test
    void operationsSeparatesPassengerTurnoverFromPlatformNet() {
        prepareBill();
        money.pay(rider, order, "pay", "WECHAT", "SUCCESS");
        money.refund(admin, order, n("1.03"), "adjust", "平台责任", PASSWORD, "PLATFORM");
        String token = "Bearer " + auth.login(admin.username(), PASSWORD).get("token");
        var overview = (Map<?, ?>)workspace.overview(token, 0, 0);
        var stats = (Map<?, ?>)overview.get("stats");
        assertEquals(0, n("18.00").compareTo((BigDecimal)stats.get("gross")));
        assertEquals(0, n("1.03").compareTo((BigDecimal)stats.get("refunded")));
        assertEquals(0, n("3.39").compareTo((BigDecimal)stats.get("platform_net")));
        assertEquals(n("13.58"), balance(driver));
        var report = (Map<?, ?>)analytics.business(token, null, null);
        var row = (Map<?, ?>)((java.util.List<?>)report.get("rows")).getFirst();
        for (String field : java.util.List.of("gross", "refunded", "platform_net")) {
            assertEquals(0, ((BigDecimal)stats.get(field)).compareTo(n(row.get(field).toString())));
        }
        assertEquals(0, n("13.58").compareTo(n(row.get("driver_net").toString())));
    }

    @Test
    void multiplePendingRefundsReserveOnlyNetAndAllocateRoundingInSettlementOrder() {
        rate("33.33");
        prepareBill();
        rate("0");
        money.pay(rider, order, "pay", "WECHAT", "SUCCESS");
        assertEquals(n("12.00"), balance(driver));
        money.bindPayoutAccount(driver, "DEMO", PASSWORD);
        String hold = id(money.withdraw(driver, n("12"), "DEMO", "hold", PASSWORD));
        assertEquals(n("12.00"), ((Map<?, ?>)money.wallet(driver)).get("withdrawal_hold"));
        String first = refund("0.01", "p1");
        String second = refund("0.01", "p2");
        String rejected = refund("0.01", "p3");
        assertEquals(n("0.02"), splits.reserved(driver.id()));
        money.reviewRefund(admin, rejected, false, PASSWORD, "撤销第三笔");
        assertEquals(n("0.01"), splits.reserved(driver.id()));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM money_refund_splits", Integer.class));
        money.reviewWithdrawal(admin, hold, false, PASSWORD, "释放占款");
        assertEquals(n("11.99"), ((Map<?, ?>)money.wallet(driver)).get("withdrawable"));
        money.reviewRefund(admin, second, true, PASSWORD, "先处理第二笔");
        money.recheckRefund(second);
        money.recheckRefund(first);
        money.recheckRefund(rejected);
        assertEquals(n("0.01"), amount("SELECT driver_amount FROM money_refund_splits WHERE refund_id=?", second));
        assertEquals(n("0.01"), amount("SELECT platform_amount FROM money_refund_splits WHERE refund_id=?", first));
        assertEquals(n("11.99"), balance(driver));
        refund("17.98", "rest");
        assertEquals(n("0.00"), balance(driver));
        assertEquals(n("6.00"), amount("SELECT SUM(platform_amount) FROM money_refund_splits"));
    }

    @Test
    void allPlatformStillWritesZeroDriverEvidenceAndRefundsWithoutAvailableBalance() {
        rate("100");
        prepareBill();
        String payment = id(money.pay(rider, order, "pay", "ALIPAY", "UNKNOWN"));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM money_payment_splits", Integer.class));
        money.resolve(admin, payment, true, PASSWORD);
        money.resolve(admin, payment, true, PASSWORD);
        assertEquals(n("0.00"), amount("SELECT delta FROM money_ledger WHERE kind='INCOME'"));
        refund("18", "full");
        assertEquals(n("0.00"), amount("SELECT delta FROM money_ledger WHERE kind='REFUND_DEBIT'"));
        assertEquals(n("18.00"), amount("SELECT platform_amount FROM money_refund_splits"));
        assertEquals(n("0.00"), balance(driver));
    }

    @Test
    void recoveryChecksPlatformAndDriverTogetherBeforeRestoringSuccess() {
        prepareBill();
        String payment = id(money.pay(rider, order, "pay", "WECHAT", "SUCCESS"));
        db.update("UPDATE money_payments SET status='UNKNOWN' WHERE id=?", payment);
        db.update("UPDATE ride_orders SET status='PAYMENT_REQUESTED' WHERE id=?", order);
        db.update("UPDATE money_payment_splits SET platform_amount=3.59 WHERE payment_id=?", payment);
        money.recheckPayment(payment);
        assertEquals("UNKNOWN", money.checkout(rider, order).status());
        db.update("UPDATE money_payment_splits SET platform_amount=3.60 WHERE payment_id=?", payment);
        money.recheckPayment(payment);
        money.recheckPayment(payment);
        assertEquals("PAID", money.checkout(rider, order).orderStatus());
        assertEquals(n("14.40"), balance(driver));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM money_ledger WHERE kind='INCOME'", Integer.class));
    }

    @Test
    void zeroRateAndMissingLegacySnapshotPreserveFullDriverIncome() {
        rate("0");
        prepareBill();
        money.pay(rider, order, "p1", "ALIPAY", "SUCCESS");
        assertEquals(n("18.00"), balance(driver));
        rate("30");
        prepareBill();
        db.update("DELETE FROM money_order_splits WHERE order_id=?", order);
        String payment = id(money.pay(rider, order, "p2", "WECHAT", "SUCCESS"));
        assertEquals(n("36.00"), balance(driver));
        db.update("DELETE FROM money_payment_splits WHERE payment_id=?", payment);
        refund("18.00", "legacy");
        assertEquals(n("18.00"), balance(driver));
    }

    @Test
    void rateConfigurationRequiresAdminPasswordAndValidPercentage() {
        assertThrows(ApiError.Failure.class, () -> splits.rates(driver, null));
        assertThrows(ApiError.Failure.class, () -> splits.saveRate(driver, "SPLIT", "STANDARD", n("1"), PASSWORD));
        assertThrows(ApiError.Failure.class, () -> splits.saveRate(admin, "SPLIT", "STANDARD", n("1"), "wrong"));
        for (var invalid : new String[] {"-0.01", "100.01", "0.001"}) {
            assertThrows(ApiError.Failure.class, () -> rate(invalid));
        }
    }
}
