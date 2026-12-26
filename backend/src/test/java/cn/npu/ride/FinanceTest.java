package cn.npu.ride;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:money_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.port=1", "ride.finance.recovery-ms=3600000"})
@AutoConfigureMockMvc
class FinanceTest extends CachedRouteFixture {
    @Autowired
    DriverEligibilityService eligibility;
    @Autowired
    FinanceRecovery recovery;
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
    @Autowired
    MockMvc http;
    AuthService.User passenger, driver, admin, other;
    long id;
    String token;
    final String password = "test-password-123";

    BigDecimal n(String v) {
        return new BigDecimal(v);
    }

    @BeforeEach
    void setup() {
        for (String table : List.of("ride_refund_receipt", "ride_cancellation", "ride_booking", "money_refunds",
            "money_withdrawals", "money_topups", "money_ledger", "money_payments", "money_wallets", "fare_bills",
            "fare_order_quotes", "fare_quotes", "fare_rules", "fare_cities", "ride_events", "ride_orders",
            "ride_users")) {
            db.update("DELETE FROM " + table);
        }
        passenger = auth.register("money_passenger", password, "PASSENGER");
        driver = auth.register("money_driver", password, "DRIVER");
        other = auth.register("money_other", password, "PASSENGER");
        auth.bootstrapAdmin("money_admin", password);
        admin = auth.find(db.queryForObject("SELECT id FROM ride_users WHERE username='money_admin'", Long.class));
        pricing.city("XIAN", "西安", true);
        pricing.rule("XIAN", "STANDARD", n("10"), n("3"), n("2"), n("0"));
        IdentityFixture.submit(db, driver.id(), "陕A10205", "STANDARD");
        eligibility.approveAndBind(driver.id(), "陕A10205", "STANDARD");
        driver = auth.find(driver.id());
        @SuppressWarnings("unchecked")
        var q = (Map<String, Object>)pricing.quote(passenger.id(), "XIAN", "STANDARD", cacheRoute(5000, 600), n("5"),
            n("10"));
        id = ((Number)orders.createQuoted(passenger, q.get("id").toString(), "学校", "车站", q.get("id").toString())
            .get("id")).longValue();
        db.update("UPDATE ride_orders SET driver_id=?,status='FINISHED' WHERE id=?", driver.id(), id);
        pricing.settle(driver, id, q.get("id").toString(), n("7"), n("20"));
        orders.action(driver, id, "request-payment");
        token = auth.login(passenger.username(), password).get("token").toString();
    }

    BigDecimal balance(AuthService.User u) {
        return (BigDecimal)((Map<?, ?>)money.wallet(u)).get("balance");
    }

    @Test
    void paymentCreditsOnceAndOrderUpdates() {
        var first = money.pay(passenger, id, "p1", "ALIPAY", "SUCCESS");
        assertEquals(first, money.pay(passenger, id, "p1", "ALIPAY", "SUCCESS"));
        assertEquals(n("14.40"), balance(driver));
        assertEquals("PAID", orders.detail(passenger, id).get("status"));
        assertThrows(ApiError.Failure.class, () -> money.pay(passenger, id, "p2", "ALIPAY", "SUCCESS"));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM money_ledger WHERE kind='INCOME'", Integer.class));
        assertEquals(1, db.queryForObject("""
            SELECT COUNT(*) FROM money_payment_splits
            WHERE platform_rate=20 AND platform_amount=3.60 AND driver_amount=14.40
            """, Integer.class));
        assertEquals(n("14.40"), ((Map<?, ?>)money.summary(driver)).get("ledger_balance"));
        assertThrows(ApiError.Failure.class, () -> orders.action(passenger, id, "pay"));
    }

    @Test
    void unknownPaymentBlocksNewAttemptAndCanResolveIdempotently() {
        @SuppressWarnings("unchecked")
        var p = (Map<String, Object>)money.pay(passenger, id, "unknown", "WECHAT", "UNKNOWN");
        assertEquals(n("0.00"), balance(driver));
        assertThrows(ApiError.Failure.class, () -> money.pay(passenger, id, "new", "ALIPAY", "SUCCESS"));
        money.resolve(admin, p.get("id").toString(), true, password);
        money.resolve(admin, p.get("id").toString(), true, password);
        assertEquals(n("14.40"), balance(driver));
    }

    @Test
    void failedAttemptCanRetryAndBalancePaymentChecksFunds() {
        money.pay(passenger, id, "failed", "ALIPAY", "FAILURE");
        assertThrows(ApiError.Failure.class, () -> money.pay(passenger, id, "empty", "BALANCE", "SUCCESS"));
        money.topup(admin, passenger.id(), n("30"), "seed", password);
        money.topup(admin, passenger.id(), n("30"), "seed", password);
        money.pay(passenger, id, "balance", "BALANCE", "SUCCESS");
        assertEquals(n("12.00"), balance(passenger));
        assertEquals(n("14.40"), balance(driver));
    }

    @Test
    void partialRefundIsIdempotentAndCannotOverRefund() {
        money.pay(passenger, id, "paid", "ALIPAY", "SUCCESS");
        var r = money.refund(admin, id, n("5"), "refund1", "演示退款", password);
        assertEquals(r, money.refund(admin, id, n("5"), "refund1", "演示退款", password));
        assertEquals(n("10.40"), balance(driver));
        assertThrows(ApiError.Failure.class, () -> money.refund(admin, id, n("14"), "refund2", "超额", password));
        assertThrows(ApiError.Failure.class, () -> money.refund(passenger, id, n("1"), "refund3", "越权", password));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM money_refunds", Integer.class));
    }

    @Test
    void concurrentReplayAndLostResponseReturnOneWithdrawal() throws Exception {
        money.pay(passenger, id, "income", "WECHAT", "SUCCESS");
        money.bindPayoutAccount(driver, "DEMO", password);
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(4)) {
            Callable<Object> submit = () -> {
                gate.await();
                return money.withdraw(driver, n("10"), "DEMO", "same-request", password);
            };
            var calls = java.util.stream.IntStream.range(0, 4).mapToObj(i -> pool.submit(submit)).toList();
            gate.countDown();
            var first = (Map<?, ?>)calls.getFirst().get(15, TimeUnit.SECONDS);
            for (var call : calls) {
                assertEquals(first, call.get(15, TimeUnit.SECONDS));
            }
            String path = "/api/finance/withdrawals/lookup";
            String body = "{\"requestKey\":\"same-request\"}";
            String bearer = "Bearer " + auth.login(driver.username(), password).get("token");
            http.perform(post(path).header("Authorization", bearer).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.withdrawal.id").value(first.get("id")))
                .andExpect(jsonPath("$.withdrawal.account_label").doesNotExist())
                .andExpect(jsonPath("$.withdrawal.request_key").doesNotExist());
            var second = auth.register("separate_wallet", password, "DRIVER");
            http.perform(
                post(path).header("Authorization", "Bearer " + auth.login(second.username(), password).get("token"))
                    .contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.found").value(false));
            http.perform(
                post(path).header("Authorization", "Bearer " + token).contentType("application/json").content(body))
                .andExpect(status().isForbidden());
            assertThrows(ApiError.Failure.class,
                () -> money.withdraw(driver, n("1"), "DEMO", "same-request", password));
            assertEquals(n("4.40"), balance(driver));
            assertEquals(1,
                db.queryForObject("SELECT COUNT(*) FROM money_ledger WHERE kind='WITHDRAW_HOLD'", Integer.class));
        }
    }

    @Test
    void competingReviewsCommitOneDecision() throws Exception {
        money.pay(passenger, id, "income", "WECHAT", "SUCCESS");
        money.bindPayoutAccount(driver, "DEMO", password);
        var w = (Map<?, ?>)money.withdraw(driver, n("10"), "DEMO", "audit", password);
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var calls = List.of(true, false).stream().map(approve -> pool.submit(() -> {
                gate.await();
                try {
                    money.reviewWithdrawal(admin, w.get("id").toString(), approve, password, "复核完成");
                    return true;
                } catch (ApiError.Failure conflict) {
                    assertTrue(conflict.getMessage().contains("已处理"));
                    return false;
                }
            })).toList();
            gate.countDown();
            boolean paid = calls.getFirst().get(15, TimeUnit.SECONDS);
            assertNotEquals(paid, calls.getLast().get(15, TimeUnit.SECONDS));
            var result = (Map<?, ?>)money.lookupWithdrawal(driver, "audit").get("withdrawal");
            assertEquals(paid ? "PAID" : "REJECTED", result.get("status"));
            assertEquals(n(paid ? "4.40" : "14.40"), balance(driver));
            assertEquals(paid ? 0 : 1,
                db.queryForObject("SELECT COUNT(*) FROM money_ledger WHERE kind='WITHDRAW_RELEASE'", Integer.class));
        }
    }

    @Test
    void largeWithdrawalHistoryKeepsStablePagesAndOwnerScope() throws Exception {
        db.update("""
            INSERT INTO money_withdrawals(id,owner_id,amount,account_label,status,request_key,created_at)
            SELECT CONCAT('bulk-',x),?,1,'TEST','PAID',CONCAT('key-',x),CURRENT_TIMESTAMP
            FROM SYSTEM_RANGE(1,5000) AS series(x)
            """, driver.id());
        var second = auth.register("history_other", password, "DRIVER");
        db.update("""
            INSERT INTO money_withdrawals(id,owner_id,amount,account_label,status,request_key)
            VALUES('other-id',?,1,'OTHER','PAID','key-1')
            """, second.id());
        var bearer = "Bearer " + auth.login(driver.username(), password).get("token");
        var seen = new HashSet<String>();
        for (int page : List.of(1, 2, 50)) {
            var result = http
                .perform(get("/api/finance/withdrawals?page=" + page + "&size=100&status=PAID").header("Authorization",
                    bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(5000))
                .andExpect(jsonPath("$.items.length()").value(100)).andReturn().getResponse();
            var items = new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.getContentAsByteArray())
                .path("items");
            for (var row : items) {
                assertTrue(seen.add(row.path("id").asText()));
            }
        }
        assertFalse(seen.contains("other-id"));
        http.perform(get("/api/finance/withdrawals?page=1&size=101").header("Authorization", bearer))
            .andExpect(status().isBadRequest());
    }

    @Test
    void rejectedWithdrawalRestoresFundsOnce() {
        money.bindPayoutAccount(driver, "DEMO-ACCOUNT", password);
        money.pay(passenger, id, "paid", "ALIPAY", "SUCCESS");
        @SuppressWarnings("unchecked")
        var w = (Map<String, Object>)money.withdraw(driver, n("10"), "DEMO-ACCOUNT", "w1", password);
        assertEquals(w, money.withdraw(driver, n("10"), "DEMO-ACCOUNT", "w1", password));
        assertEquals(n("4.40"), balance(driver));
        money.reviewWithdrawal(admin, w.get("id").toString(), false, password, "资料不完整");
        money.reviewWithdrawal(admin, w.get("id").toString(), false, password, "资料不完整");
        assertEquals(n("14.40"), balance(driver));
        assertThrows(ApiError.Failure.class, () -> money.withdraw(driver, n("1"), "DEMO", "w2", "wrong-password"));
    }

    @Test
    void concurrentWithdrawalsNeverOverdraw() throws Exception {
        money.bindPayoutAccount(driver, "DEMO", password);
        money.pay(passenger, id, "paid", "ALIPAY", "SUCCESS");
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                String key = "race" + i;
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        money.withdraw(driver, n("12"), "DEMO", key, password);
                        return true;
                    } catch (ApiError.Failure e) {
                        return false;
                    }
                }));
            }
            start.countDown();
            int successes = 0;
            for (var f : futures) {
                if (f.get(15, TimeUnit.SECONDS)) {
                    successes++;
                }
            }
            assertEquals(1, successes);
            assertEquals(n("2.40"), balance(driver));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void balanceRefundAndApprovedWithdrawalAreConsistent() {
        money.bindPayoutAccount(driver, "DEMO", password);
        money.topup(admin, passenger.id(), n("30"), "seed", password);
        money.pay(passenger, id, "paid", "BALANCE", "SUCCESS");
        money.refund(admin, id, n("3"), "r1", "部分退款", password);
        assertEquals(n("15.00"), balance(passenger));
        assertEquals(n("12.00"), balance(driver));
        @SuppressWarnings("unchecked")
        var w = (Map<String, Object>)money.withdraw(driver, n("10"), "DEMO", "w1", password);
        money.reviewWithdrawal(admin, w.get("id").toString(), true, password, null);
        money.reviewWithdrawal(admin, w.get("id").toString(), true, password, null);
        assertEquals(n("2.00"), balance(driver));
        assertThrows(ApiError.Failure.class,
            () -> money.reviewWithdrawal(admin, w.get("id").toString(), false, password, "资料不完整"));
        var pending = (Map<?, ?>)money.refund(admin, id, n("6"), "r2", "余额不足", password);
        assertEquals("PENDING", pending.get("status"));
        assertEquals(n("2.00"), balance(driver));
        assertEquals(n("15.00"), balance(passenger));
        assertEquals(n("3.00"),
            db.queryForObject("SELECT SUM(amount) FROM money_refunds WHERE status='SUCCESS'", BigDecimal.class));
        assertEquals(n("9.00"), money.checkout(passenger, id).refundable());
        assertThrows(ApiError.Failure.class,
            () -> money.reviewRefund(admin, pending.get("id").toString(), false, password, " "));
        money.reviewRefund(admin, pending.get("id").toString(), false, password, "核对后改由原渠道重新处理");
        assertEquals(n("15.00"), money.checkout(passenger, id).refundable());
        assertEquals(n("2.00"), balance(driver));
    }

    @Test
    void concurrentPaymentsOnlyCreditOnce() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            List<Future<Object>> fs = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                fs.add(pool.submit(() -> {
                    start.await();
                    return money.pay(passenger, id, "same-key", "ALIPAY", "SUCCESS");
                }));
            }
            start.countDown();
            assertEquals(fs.get(0).get(15, TimeUnit.SECONDS), fs.get(1).get(15, TimeUnit.SECONDS));
            assertEquals(n("14.40"), balance(driver));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void httpRejectsUnauthorizedInvalidAndForeignRequests() throws Exception {
        http.perform(get("/api/finance/wallet")).andExpect(status().isUnauthorized());
        http.perform(post("/api/finance/orders/" + id + "/payments").header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .content("{\"requestKey\":\"\",\"channel\":\"ALIPAY\",\"outcome\":\"SUCCESS\"}"))
            .andExpect(status().isBadRequest());
        String foreign = auth.login(other.username(), password).get("token").toString();
        http.perform(get("/api/finance/orders/" + id + "/payments").header("Authorization", "Bearer " + foreign))
            .andExpect(status().isForbidden());
        http.perform(post("/api/finance/orders/" + id + "/payments").header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .content("{\"requestKey\":\"http1\",\"channel\":\"ALIPAY\",\"outcome\":\"SUCCESS\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCESS"));
    }

    @Test
    void frozenFundsQueueRefundAndRecoveryCannotDebitTwice() throws Exception {
        money.bindPayoutAccount(driver, "DEMO", password);
        money.topup(admin, passenger.id(), n("18"), "funds", password);
        money.pay(passenger, id, "paid", "BALANCE", "SUCCESS");
        var withdrawal = (Map<?, ?>)money.withdraw(driver, n("14.40"), "DEMO", "freeze", password);
        var ref = (Map<?, ?>)money.refund(admin, id, n("3"), "r", "核对行程", password, "DRIVER");
        assertEquals("PENDING", ref.get("status"));
        assertEquals("DRIVER", ref.get("responsibility"));
        assertEquals(n("15.00"), money.checkout(driver, id).refundable());
        assertEquals(n("3.00"), money.checkout(passenger, id).pendingRefund());
        assertEquals("PENDING", money.checkout(passenger, id).refundStatus());
        assertThrows(ApiError.Failure.class, () -> money.refund(admin, id, n("16"), "r2", "超额", password));
        assertThrows(ApiError.Failure.class, () -> money.refund(admin, id, n("3"), "r", "核对行程", password, "OTHER"));
        String withdrawalId = (String)withdrawal.get("id");
        assertThrows(ApiError.Failure.class, () -> money.reviewWithdrawal(admin, withdrawalId, true, password, null));
        assertThrows(ApiError.Failure.class, () -> money.reviewWithdrawal(admin, withdrawalId, false, password, " "));
        recovery.recover();
        assertEquals(n("0.00"), balance(driver));
        assertEquals(n("0.00"), balance(passenger));
        var review = (Map<?, ?>)money.reviewWithdrawal(admin, withdrawalId, false, password, "先处理退款");
        assertEquals("先处理退款", review.get("reason"));
        assertNotNull(review.get("expected_at"));
        assertNotNull(review.get("reviewed_at"));
        assertThrows(ApiError.Failure.class, () -> money.withdraw(driver, n("14.40"), "DEMO", "retry", password));

        String refundId = (String)ref.get("id");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var scheduled = pool.submit(() -> money.recheckRefund(refundId));
            var manual = pool.submit(() -> money.reviewRefund(admin, refundId, true, password, "核实后重试"));
            scheduled.get(15, TimeUnit.SECONDS);
            manual.get(15, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        recovery.recover();
        assertEquals(n("12.00"), balance(driver));
        assertEquals(n("3.00"), balance(passenger));
        assertEquals("PARTIAL", money.checkout(passenger, id).refundStatus());
        assertEquals(1,
            db.queryForObject("SELECT COUNT(*) FROM money_ledger WHERE kind='REFUND_DEBIT'", Integer.class));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM ride_messages WHERE order_id=? AND topic='退款成功'",
            Integer.class, id));
        var wallet = (Map<?, ?>)money.wallet(driver);
        assertEquals(n("12.00"), wallet.get("today_net"));
        money.refund(admin, id, n("15"), "final", "全额退回", password);
        assertEquals("FULL", money.checkout(driver, id).refundStatus());
        assertEquals(n("0.00"), money.checkout(driver, id).refundable());
        assertEquals(n("0.00"), balance(driver));
        assertEquals(n("18.00"), balance(passenger));
    }

    @Test
    void neitherPartyMayReviewFundsAndAdminNeedsFreshPassword() throws Exception {
        money.bindPayoutAccount(driver, "DEMO", password);
        money.pay(passenger, id, "pay", "WECHAT", "SUCCESS");
        var hold = (Map<?, ?>)money.withdraw(driver, n("4"), "DEMO", "funds", password);
        String reviewPath = "/api/finance/withdrawals/" + hold.get("id") + "/review";
        String refundPath = "/api/finance/orders/" + id + "/refunds";
        for (var actor : List.of(passenger, driver, admin)) {
            String bearer = "Bearer " + auth.login(actor.username(), password).get("token");
            String secret = actor == admin ? "incorrect" : password;
            http.perform(post(reviewPath).header("Authorization", bearer).contentType("application/json").content("""
                {"approved":true,"password":"%s"}
                """.formatted(secret))).andExpect(status().isForbidden());
            http.perform(post(refundPath).header("Authorization", bearer).contentType("application/json").content("""
                {"amount":3,"reason":"核对金额","requestKey":"unauthorized","password":"%s"}
                """.formatted(secret))).andExpect(status().isForbidden());
        }
        assertEquals(n("10.40"), balance(driver));
        assertEquals("PENDING",
            db.queryForObject("SELECT status FROM money_withdrawals WHERE id=?", String.class, hold.get("id")));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM money_refunds WHERE order_id=?", Integer.class, id));
    }

    @Test
    void refundRequiresOriginalPaymentEvidenceIncludingWhenRetrying() {
        money.bindPayoutAccount(driver, "DEMO", password);
        money.topup(admin, passenger.id(), n("18"), "seed", password);
        var paid = (Map<?, ?>)money.pay(passenger, id, "pay", "BALANCE", "SUCCESS");
        var hold = (Map<?, ?>)money.withdraw(driver, n("14.40"), "DEMO", "hold", password);
        var queued = (Map<?, ?>)money.refund(admin, id, n("4"), "r1", "延迟退款", password);
        assertEquals("PENDING", queued.get("status"));
        money.reviewWithdrawal(admin, hold.get("id").toString(), false, password, "释放额度");
        // 隔离库中构造原扣款与支付记录不符。即使已登记退款、司机余额充足，也不能放款。
        String change = "UPDATE money_ledger SET delta=? WHERE reference_id=? AND kind='PAYMENT'";
        assertEquals(1, db.update(change, n("-17"), paid.get("id")));
        String refundId = queued.get("id").toString();
        assertEquals(409,
            assertThrows(ApiError.Failure.class, () -> money.refund(admin, id, n("5"), "r2", "另一笔", password))
                .status());
        assertEquals(409,
            assertThrows(ApiError.Failure.class, () -> money.reviewRefund(admin, refundId, true, password, "重试"))
                .status());
        recovery.recover();
        assertEquals(1, db.queryForObject("""
            SELECT COUNT(*) FROM money_refund_reviews WHERE refund_id=? AND last_checked IS NOT NULL
            AND attempts>=2 AND note LIKE '%流水不符%'
            """, Integer.class, refundId));
        assertEquals("PENDING", money.checkout(passenger, id).refundStatus());
        assertEquals(n("0.00"), balance(passenger));
        assertEquals(n("14.40"), balance(driver));
        assertEquals(1, db.update(change, n("-18"), paid.get("id")));
        recovery.recover();
        recovery.recover();
        assertEquals(n("4.00"), balance(passenger));
        assertEquals(n("11.20"), balance(driver));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM money_refunds WHERE order_id=?", Integer.class, id));
    }

    @Test
    void successfulPaymentsRotatePastConflictsWithoutDoubleCredit() {
        var route = cacheRoute(5000, 600);
        var earlier = java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(3600));
        for (int i = 0; i < 50; i++) {
            var quote = (Map<?, ?>)pricing.quote(passenger.id(), "XIAN", "STANDARD", route, n("5"), n("10"));
            var q = quote.get("id").toString();
            long order = ((Number)orders.createQuoted(passenger, q, "学校", "车站", q).get("id")).longValue();
            db.update("UPDATE ride_orders SET driver_id=?,status='FINISHED' WHERE id=?", driver.id(), order);
            var bill = (Map<?, ?>)pricing.settle(driver, order, q, n("7"), n("20"));
            db.update("UPDATE ride_orders SET status='PAYMENT_REQUESTED' WHERE id=?", order);
            // 隔离库模拟只恢复了支付记录、缺少原始流水和分账的旧订单。
            db.update(
                """
                    INSERT INTO money_payments(id,order_id,bill_id,passenger_id,driver_id,amount,channel,status,request_key,created_at)
                    VALUES (?,?,?,?,?,18,'WECHAT','SUCCESS','missing',?)
                    """,
                "missing-" + i, order, bill.get("id"), passenger.id(), driver.id(), earlier);
        }
        money.pay(passenger, id, "valid", "WECHAT", "SUCCESS");
        db.update("UPDATE ride_orders SET status='PAYMENT_REQUESTED' WHERE id=?", id);
        recovery.recover();
        assertEquals("PAYMENT_REQUESTED", orders.detail(passenger, id).get("status"));
        assertEquals(50, db.queryForObject("""
            SELECT COUNT(*) FROM money_payment_sync_retries
            WHERE attempts=1 AND next_check>CURRENT_TIMESTAMP AND alerted=TRUE
            """, Integer.class));
        recovery.recover();
        assertEquals("PAID", orders.detail(passenger, id).get("status"));
        assertEquals(50,
            db.queryForObject("SELECT COUNT(*) FROM money_payment_sync_retries WHERE attempts=1", Integer.class));
        db.update("UPDATE money_payment_sync_retries SET next_check=?", earlier);
        recovery.recover();
        assertEquals(50,
            db.queryForObject("SELECT COUNT(*) FROM money_payment_sync_retries WHERE attempts=2", Integer.class));
        assertEquals(50, db.queryForObject("SELECT COUNT(*) FROM ride_messages WHERE recipient=? AND topic='支付同步待核对'",
            Integer.class, admin.id()));
        assertEquals(50,
            db.queryForObject("SELECT COUNT(*) FROM ride_orders WHERE status='PAYMENT_REQUESTED'", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM money_ledger WHERE kind='INCOME'", Integer.class));
        assertEquals(n("14.40"), balance(driver));
    }

    @Test
    void restoredOrderDoesNotDuplicatePaymentOrPassengerAudit() {
        money.pay(passenger, id, "checkpoint", "WECHAT", "SUCCESS");
        db.update("UPDATE ride_orders SET status='PAYMENT_REQUESTED' WHERE id=?", id);
        recovery.recover();
        recovery.recover();
        assertEquals("PAID", orders.detail(passenger, id).get("status"));
        assertEquals(n("14.40"), balance(driver));
        assertEquals(1, db.queryForObject(
            "SELECT COUNT(*) FROM ride_events WHERE order_id=? AND action='PAYMENT_CONFIRMED'", Integer.class, id));
        assertEquals(1, db.queryForObject("""
            SELECT COUNT(*) FROM ride_events e JOIN ride_audit a ON a.event_id=e.id
            WHERE e.order_id=? AND e.action='payment-restored' AND a.actor_role='SYSTEM'
            """, Integer.class, id));
    }

    @Test
    void unknownPaymentEscalatesOnceAndRecoversOnlyFromMatchingLedger() {
        var pay = (Map<?, ?>)money.pay(passenger, id, "missing", "WECHAT", "UNKNOWN");
        String payment = (String)pay.get("id");
        db.update("UPDATE money_payments SET created_at=? WHERE id=?",
            java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(1200)), payment);
        recovery.recover();
        recovery.recover();
        assertEquals("UNKNOWN", money.checkout(driver, id).status());
        assertEquals(1,
            db.queryForObject("SELECT COUNT(*) FROM ride_messages WHERE recipient=? AND topic='支付待核对' AND order_id=?",
                Integer.class, driver.id(), id));
        assertThrows(ApiError.Failure.class, () -> money.pay(passenger, id, "other", "WECHAT", "SUCCESS"));
        // 已入账但支付确认丢失，补查只恢复原记录。
        money.wallet(driver);
        db.update("UPDATE money_wallets SET balance=14.40 WHERE owner_id=?", driver.id());
        db.update("INSERT INTO money_ledger(owner_id,delta,kind,reference_id) VALUES (?,14.40,'INCOME',?)", driver.id(),
            payment);
        // 新订单缺少分账凭据时，即使司机净额正确也不能直接确认支付。
        recovery.recover();
        assertEquals("UNKNOWN", money.checkout(driver, id).status());
        db.update("""
            INSERT INTO money_payment_splits(payment_id,platform_rate,platform_amount,driver_amount)
            VALUES (?,20,3.60,14.40)
            """, payment);
        db.update("UPDATE ride_orders SET amount=17 WHERE id=?", id);
        recovery.recover();
        assertEquals("UNKNOWN",
            db.queryForObject("SELECT status FROM money_payments WHERE id=?", String.class, payment));
        assertThrows(ApiError.Failure.class, () -> money.resolve(admin, payment, true, password));
        db.update("UPDATE ride_orders SET amount=18 WHERE id=?", id);
        recovery.recover();
        recovery.recover();
        assertEquals("SUCCESS", money.checkout(passenger, id).status());
        assertEquals("PAID", orders.detail(driver, id).get("status"));
        assertEquals(n("14.40"), balance(driver));
        assertEquals(1,
            db.queryForObject("SELECT COUNT(*) FROM money_ledger WHERE reference_id=?", Integer.class, payment));
    }

    @Test
    void adminReconcilesLedgerAndFindsOlderWithdrawals() throws Exception {
        money.pay(passenger, id, "paid", "WECHAT", "SUCCESS");
        var adminToken = "Bearer " + auth.login(admin.username(), password).get("token");
        var driverToken = "Bearer " + auth.login(driver.username(), password).get("token");
        String path = "/api/finance/reconciliation";
        http.perform(get(path).header("Authorization", driverToken)).andExpect(status().isForbidden());
        http.perform(get(path).header("Authorization", adminToken)).andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(0));
        db.update("UPDATE money_wallets SET balance=15.40 WHERE owner_id=?", driver.id());
        http.perform(get(path).header("Authorization", adminToken)).andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].issue").value("钱包与流水不符"));
        http.perform(get(path + "?issuesOnly=false&kind=PAYMENT").header("Authorization", adminToken))
            .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].status").value("SUCCESS"));
        db.update("INSERT INTO money_ledger(owner_id,delta,kind,reference_id) VALUES (?,1,'INCOME','orphan')",
            driver.id());
        http.perform(get(path).header("Authorization", adminToken)).andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].kind").value("LEDGER"));
        String w = "/api/finance/withdrawals";
        for (int i = 0; i < 105; i++) {
            db.update("""
                INSERT INTO money_withdrawals(id,owner_id,amount,account_label,status,request_key)
                VALUES (?,?,1,'D',?,?)
                """, "test-" + i, driver.id(), i == 0 ? "PENDING" : "REJECTED", "batch-" + i);
        }
        http.perform(get(w + "?page=2&size=100").header("Authorization", driverToken)).andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(5));
        http.perform(get(w + "?page=1&status=PENDING").header("Authorization", adminToken)).andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value("test-0"));
        http.perform(get(w + "?ownerId=" + passenger.id()).header("Authorization", driverToken))
            .andExpect(status().isForbidden());
        http.perform(get(w + "?size=101").header("Authorization", adminToken)).andExpect(status().isBadRequest());
        http.perform(get(w).header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
    }
}
