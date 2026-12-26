package cn.npu.payment;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static cn.npu.payment.Store.number;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LedgerTest extends FundsTestSupport {
    private void balances(long owner, long available, long frozen, long withdrawing) {
        var wallet = wallets.wallet(owner);
        assertEquals(available, number(wallet, "balanceFen"));
        assertEquals(frozen, number(wallet, "frozenFen"));
        assertEquals(withdrawing, number(wallet, "withdrawalFrozenFen"));
        assertEquals(available + frozen, number(wallet, "totalFen"));
    }

    private void posting(String kind, String ref, String debit, String credit, long amount) {
        var row = store.one("SELECT * FROM fund_journal WHERE kind=? AND reference_id=?", kind, ref);
        assertEquals(debit, row.get("debitAccount"));
        assertEquals(credit, row.get("creditAccount"));
        assertEquals(amount, number(row, "amountFen"));
    }

    @Test
    void internalPaymentAndRefundBalanceTheClearingAccount() {
        wallets.topup(admin.id(), new Requests.Topup("initial", passenger.id(), 2500, "test"));
        String attempt = (String)pay("unknown", "BALANCE", "UNKNOWN").get("id");
        balances(passenger.id(), 500, 2000, 0);
        funds.resolvePayment(attempt, false);
        balances(passenger.id(), 2500, 0, 0);
        posting("PAYMENT_RELEASE", attempt, "FROZEN", "AVAILABLE", 2000);

        String payment = (String)pay("paid", "BALANCE", "SUCCESS").get("id");
        posting("PAYMENT_DEBIT", payment, "AVAILABLE", "FROZEN", 2000);
        posting("PAYMENT_CAPTURE", payment, "FROZEN", "CLEARING", 2000);
        posting("INCOME", payment, "CLEARING", "AVAILABLE", 2000);
        balances(passenger.id(), 500, 0, 0);
        String refund = (String)funds.refund(orderId, admin, refund("r", 300)).get("id");
        balances(driver, 1700, 300, 0);
        funds.resolveRefund(refund, true);
        posting("REFUND_CAPTURE", refund, "FROZEN", "CLEARING", 300);
        posting("REFUND_CREDIT", refund, "CLEARING", "AVAILABLE", 300);
        balances(driver, 1700, 0, 0);
        balances(passenger.id(), 800, 0, 0);
        assertEquals(0, store.count("""
            SELECT SUM(CASE WHEN credit_account='CLEARING' THEN amount_fen
                            WHEN debit_account='CLEARING' THEN -amount_fen ELSE 0 END) FROM fund_journal
            """));
    }

    @Test
    void pendingWithdrawalIsASubsetOfFrozenFunds() {
        pay("paid", "ALIPAY", "SUCCESS");
        wallets.account(driver, "demo");
        String refund = (String)funds.refund(orderId, admin, refund("r", 300)).get("id");
        var request = new Requests.Withdrawal("w", 1000, "demo", "test");
        String withdrawal = (String)wallets.withdraw(driver, request).get("id");
        wallets.withdraw(driver, request);
        balances(driver, 700, 1300, 1000);
        wallets.review(withdrawal, true, admin.id());
        wallets.review(withdrawal, true, admin.id());
        balances(driver, 700, 300, 0);
        posting("WITHDRAW_CAPTURE", withdrawal, "FROZEN", "EXTERNAL", 1000);
        funds.resolveRefund(refund, false);
        balances(driver, 1000, 0, 0);
        posting("REFUND_RELEASE", refund, "FROZEN", "AVAILABLE", 300);
    }

    @Test
    void inconsistentHoldRollsBackBothConfirmationAndRelease() {
        pay("paid", "WECHAT", "SUCCESS");
        String id = (String)funds.refund(orderId, admin, refund("r", 300)).get("id");
        store.db.update("UPDATE fund_holds SET amount_fen=301 WHERE reference_id=?", id);
        assertThrows(ResponseStatusException.class, () -> funds.resolveRefund(id, true));
        assertThrows(ResponseStatusException.class, () -> funds.resolveRefund(id, false));
        assertEquals("PROCESSING", store.one("SELECT status FROM refunds WHERE id=?", id).get("status"));
        assertEquals(1700, balance(driver));
        assertEquals(1, store.count("SELECT COUNT(*) FROM entries WHERE reference_id=?", id));
        assertEquals(1, store.count("SELECT COUNT(*) FROM fund_journal WHERE reference_id=?", id));
    }

    @Test
    void upgradeRestoresPastAndPendingHoldsWithoutMovingMoneyAgain() throws Exception {
        pay("paid", "WECHAT", "SUCCESS");
        wallets.account(driver, "demo");
        String captured = (String)funds.refund(orderId, admin, refund("r", 300)).get("id");
        funds.resolveRefund(captured, true);
        String released = (String)wallets.withdraw(driver, new Requests.Withdrawal("w", 500, "demo", "test")).get("id");
        wallets.review(released, false, admin.id());
        String pending = (String)wallets.withdraw(driver, new Requests.Withdrawal("w2", 400, "demo", "test")).get("id");
        // Simulate a V5 snapshot immediately after the V6 DDL committed, before its data migration.
        store.db.update("DELETE FROM fund_holds");
        store.db.update("DELETE FROM fund_journal");
        store.db.update("DELETE FROM fund_schema_versions WHERE version_id=6");
        migrations.migrate();
        transactions.executeWithoutResult(tx -> Ledger.backfill(store.db));
        assertEquals(5, store.count("SELECT COUNT(*) FROM entries"));
        assertEquals(6, store.count("SELECT COUNT(*) FROM fund_journal"));
        assertEquals(2, store.count("SELECT COUNT(*) FROM fund_events"));
        posting("REFUND_CAPTURE", captured, "FROZEN", "CLEARING", 300);
        posting("WITHDRAW_RELEASE", released, "FROZEN", "AVAILABLE", 500);
        balances(driver, 1300, 400, 400);
        wallets.review(pending, false, admin.id());
        balances(driver, 1700, 0, 0);
    }
}
