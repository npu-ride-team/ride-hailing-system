package cn.npu.payment;

import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ItemReconciliationTest extends FundsTestSupport {
    @Autowired
    ItemReconciliation items;
    @Autowired
    ReconcileJob job;

    @Test
    void offsettingErrorsRemainVisibleByOrderEvenWhenWalletBalancesMatch() throws Exception {
        String first = (String)pay("first", "WECHAT", "SUCCESS").get("id");
        String second = (String)funds.pay(passenger, 42, new Peers.Order(42, 11, driver, "PAYMENT_REQUESTED"),
            new Peers.Bill("b2", 42, 11, 3000), new Requests.Payment("second", "WECHAT", "SUCCESS")).get("id");
        store.db.update("UPDATE entries SET delta_fen=2100 WHERE reference_id=?", first);
        store.db.update("UPDATE entries SET delta_fen=2900 WHERE reference_id=?", second);
        assertTrue(wallets.differences().isEmpty());
        var report = items.inspect();
        assertEquals(2, report.count());
        assertTrue(report.items()
            .contains(new ItemReconciliation.Difference("INCOME", first, driver, 41L, 2000, 2100, 100, "流水金额不符")));
        assertTrue(report.items()
            .contains(new ItemReconciliation.Difference("INCOME", second, driver, 42L, 3000, 2900, -100, "流水金额不符")));
        job.inspect();
        assertEquals("MISMATCH", job.report().get("state"));
        assertEquals(2L, job.report().get("items"));

        when(peers.identity("Bearer admin")).thenReturn(admin);
        when(peers.identity("Bearer passenger")).thenReturn(passenger);
        String path = "/api/finance/reconciliation/items";
        api.perform(get(path).header("Authorization", "Bearer passenger")).andExpect(status().isForbidden());
        api.perform(get(path).header("Authorization", "Bearer admin")).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].ownerId").value(driver))
            .andExpect(jsonPath("$[0].issue").value("流水金额不符"));
    }

    @Test
    void misplacedIncomeHasBothAMissingAndAnUnexpectedEntry() {
        pay("pay", "WECHAT", "SUCCESS");
        wallets.wallet(99);
        store.db.update("UPDATE entries SET owner_id=99 WHERE kind='INCOME'");
        var report = items.inspect();
        assertEquals(2, report.count());
        assertEquals("缺少流水", report.items().get(0).issue());
        assertEquals(driver, report.items().get(0).ownerId());
        assertEquals("多余流水", report.items().get(1).issue());
        assertEquals(99L, report.items().get(1).ownerId());
    }

    @Test
    void anImportedPaymentCanHaveBothLegacyAndNewRefunds() {
        String payment = (String)pay("old", "ALIPAY", "SUCCESS").get("id");
        store.db.update("UPDATE payments SET outcome='LEGACY' WHERE id=?", payment);
        transactions.executeWithoutResult(tx -> {
            store.db.update("""
                INSERT INTO refunds(id,payment_id,order_id,amount_fen,reason,actor_id,status,request_key,created_at)
                VALUES('legacy-refund',?,?,300,'correction',?,'SUCCESS','legacy',CURRENT_TIMESTAMP)
                """, payment, orderId, admin.id());
            store.move(driver, -300, "REFUND_DEBIT", "legacy-refund");
        });
        String refund = (String)funds.refund(orderId, admin, refund("new", 300)).get("id");
        funds.resolveRefund(refund, true);
        assertEquals(0, items.inspect().count());
    }

    @Test
    void holdsCapturesAndReleasesReconcileIndependentlyOfAvailableMoney() {
        wallets.topup(admin.id(), new Requests.Topup("top", 11, 2000, "test"));
        String failed = (String)pay("first", "BALANCE", "UNKNOWN").get("id");
        assertEquals(0, items.inspect().count());
        funds.resolvePayment(failed, false);
        pay("second", "BALANCE", "SUCCESS");
        String refund = (String)funds.refund(orderId, admin, refund("refund", 300)).get("id");
        funds.resolveRefund(refund, true);
        wallets.account(driver, "wallet");
        String withdrawal =
            (String)wallets.withdraw(driver, new Requests.Withdrawal("w", 100, "wallet", "test")).get("id");
        assertEquals(0, items.inspect().count());
        wallets.review(withdrawal, false, admin.id());
        assertEquals(0, items.inspect().count());
        store.db.update("UPDATE fund_holds SET status='HELD' WHERE kind='WITHDRAW_HOLD'");
        store.db.update("UPDATE fund_journal SET amount_fen=250 WHERE kind='REFUND_CAPTURE'");
        store.db.update("DELETE FROM fund_journal WHERE kind='PAYMENT_CAPTURE'");
        var report = items.inspect();
        assertEquals(3, report.count());
        assertEquals(Set.of("冻结状态不符", "分录金额不符", "缺少分录"),
            report.items().stream().map(ItemReconciliation.Difference::issue).collect(Collectors.toSet()));
    }
}
