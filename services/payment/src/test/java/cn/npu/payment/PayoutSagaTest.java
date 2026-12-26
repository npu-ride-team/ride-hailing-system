package cn.npu.payment;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import static cn.npu.payment.Store.number;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@TestPropertySource(properties = "funds.payout-enabled=true")
class PayoutSagaTest extends FundsTestSupport {
    @Autowired
    PayoutSaga saga;
    @Autowired
    ItemReconciliation reconciliation;

    private String approve() {
        pay("p", "ALIPAY", "SUCCESS");
        wallets.account(driver, "demo");
        String id = (String)wallets.withdraw(driver, new Requests.Withdrawal("w", 500, "demo", "test")).get("id");
        assertEquals("PROCESSING", wallets.review(id, true, admin.id()).get("status"));
        assertEquals("PROCESSING", wallets.review(id, true, admin.id()).get("status"));
        assertThrows(ResponseStatusException.class, () -> wallets.review(id, false, admin.id()));
        assertEquals(1, store.count("SELECT COUNT(*) FROM payout_sagas"));
        assertEquals(1500, balance(driver));
        assertEquals(500, number(wallets.wallet(driver), "withdrawalFrozenFen"));
        return id;
    }

    private void makeDue() {
        store.db.update("UPDATE payout_sagas SET next_attempt=CURRENT_TIMESTAMP(3)");
    }

    @Test
    void mismatchedHoldBlocksTheChannelCall() {
        String id = approve();
        store.db.update("UPDATE withdrawals SET amount_fen=600 WHERE id=?", id);
        saga.run();
        verify(peers, never()).payOut(any());
        assertEquals("PENDING", store.one("SELECT state FROM payout_sagas").get("state"));
        assertEquals(500, number(wallets.wallet(driver), "frozenFen"));
        assertTrue(reconciliation.inspect().count() > 0);
    }

    @Test
    void aLostResponsePreservesTheHoldUntilConfirmed() {
        String id = approve();
        var request = new Peers.Payout(id, driver, 500, "demo");
        when(peers.payOut(request)).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }).thenReturn("UNKNOWN", "SUCCESS");
        saga.run();
        makeDue();
        saga.run();
        assertEquals(500, number(wallets.wallet(driver), "frozenFen"));
        assertEquals(0, reconciliation.inspect().count());
        makeDue();
        saga.run();
        saga.run();
        verify(peers, times(3)).payOut(request);
        assertEquals("PAID", store.one("SELECT status FROM withdrawals").get("status"));
        assertEquals("COMPLETED", store.one("SELECT state FROM payout_sagas").get("state"));
        assertEquals(0, number(wallets.wallet(driver), "frozenFen"));
        assertEquals(1500, balance(driver));
        assertEquals(0, reconciliation.inspect().count());
    }

    @Test
    void definiteFailureCompensatesExactlyOnce() {
        String id = approve();
        when(peers.payOut(any())).thenReturn("FAILED");
        saga.run();
        saga.run();
        assertEquals("FAILED", store.one("SELECT status FROM withdrawals").get("status"));
        assertEquals("COMPENSATED", store.one("SELECT state FROM payout_sagas").get("state"));
        assertEquals(1,
            store.count("SELECT COUNT(*) FROM entries WHERE kind='WITHDRAW_RELEASE' AND reference_id=?", id));
        assertEquals(1, store.count("SELECT COUNT(*) FROM fund_audit WHERE source='SAGA' AND to_status='FAILED'"));
        assertEquals(2000, balance(driver));
        assertEquals(0, number(wallets.wallet(driver), "frozenFen"));
        assertEquals(0, reconciliation.inspect().count());
    }

    @Test
    void replacedWorkerCannotReleaseTheNewWorkersSuccessfulTransfer() {
        approve();
        when(peers.payOut(any())).thenAnswer(call -> {
            makeDue();
            saga.run();
            return "FAILED";
        }).thenReturn("SUCCESS");
        saga.run();
        assertEquals("COMPLETED", store.one("SELECT state FROM payout_sagas").get("state"));
        assertEquals(0, store.count("SELECT COUNT(*) FROM entries WHERE kind='WITHDRAW_RELEASE'"));
        assertEquals(1500, balance(driver));
    }
}
