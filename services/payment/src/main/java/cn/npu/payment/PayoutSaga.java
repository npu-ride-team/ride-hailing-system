package cn.npu.payment;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import static cn.npu.payment.Store.conflict;

/** A withdrawal is frozen before approval. Only a definitive channel result can settle it. */
@Component
class PayoutSaga {
    private static final Logger LOG = LoggerFactory.getLogger(PayoutSaga.class);
    private final Store store;
    private final Peers peers;
    private final TransactionTemplate tx;

    PayoutSaga(Store store, Peers peers, TransactionTemplate tx, Migrations migrations) {
        this.store = store;
        this.peers = peers;
        this.tx = tx;
    }

    private record Attempt(Peers.Payout payout, int number) {
    }

    @Scheduled(fixedDelayString = "${funds.payout-delay-ms:2000}", initialDelayString = "${funds.payout-delay-ms:2000}")
    void run() {
        List<String> due = store.db.queryForList("""
            SELECT withdrawal_id FROM payout_sagas
            WHERE state='PENDING' AND next_attempt<=CURRENT_TIMESTAMP(3)
            ORDER BY next_attempt,withdrawal_id LIMIT 20
            """, String.class);
        for (String id : due) {
            Attempt attempt = tx.execute(ignored -> claim(id));
            if (attempt == null) {
                continue;
            }
            // The channel accepts the same withdrawal ID on every retry, including after a restart.
            String result;
            try {
                result = peers.payOut(attempt.payout());
            } catch (ResponseStatusException unavailable) {
                LOG.warn("payout_unconfirmed withdrawal={} attempt={}", id, attempt.number());
                continue;
            }
            if ("SUCCESS".equals(result) || "FAILED".equals(result)) {
                tx.executeWithoutResult(ignored -> settle(attempt, "SUCCESS".equals(result)));
            }
        }
    }

    private Attempt claim(String id) {
        int claimed = store.db.update("""
            UPDATE payout_sagas SET attempts=attempts+1, updated_at=CURRENT_TIMESTAMP(3),
                next_attempt=TIMESTAMPADD(SECOND,10,CURRENT_TIMESTAMP(3))
            WHERE withdrawal_id=? AND state='PENDING' AND next_attempt<=CURRENT_TIMESTAMP(3)
            """, id);
        if (claimed == 0) {
            return null;
        }
        var requests = store.db.query("""
            SELECT w.owner_id,w.amount_fen,w.account_label,s.attempts
            FROM payout_sagas s JOIN withdrawals w ON w.id=s.withdrawal_id
            JOIN fund_holds h ON h.owner_id=w.owner_id AND h.reference_id=w.id
              AND h.kind='WITHDRAW_HOLD' AND h.status='HELD' AND h.amount_fen=w.amount_fen
            WHERE s.withdrawal_id=? AND w.status='PROCESSING'
            """,
            (rs, i) -> new Attempt(
                new Peers.Payout(id, rs.getLong("owner_id"), rs.getLong("amount_fen"), rs.getString("account_label")),
                rs.getInt("attempts")),
            id);
        if (requests.isEmpty()) {
            LOG.warn("payout_hold_mismatch withdrawal={}", id);
            return null;
        }
        return requests.get(0);
    }

    private void settle(Attempt attempt, boolean paid) {
        var payout = attempt.payout();
        String id = payout.withdrawalId();
        // An earlier worker's reply cannot win after another worker acquired this task.
        int updated = store.db.update("""
            UPDATE payout_sagas SET state=?,updated_at=CURRENT_TIMESTAMP(3)
            WHERE withdrawal_id=? AND state='PENDING' AND attempts=?
            """, paid ? "COMPLETED" : "COMPENSATED", id, attempt.number());
        if (updated == 0) {
            return;
        }
        String next = paid ? "PAID" : "FAILED";
        conflict(store.db.update("""
            UPDATE withdrawals SET status=? WHERE id=? AND status='PROCESSING'
              AND owner_id=? AND amount_fen=? AND account_label=?
            """, next, id, payout.ownerId(), payout.amountFen(), payout.accountLabel()) == 1, "打款单与冻结申请不符");
        store.wallet(payout.ownerId());
        if (paid) {
            store.capture(payout.ownerId(), "WITHDRAW_HOLD", id, payout.amountFen());
        } else {
            store.move(payout.ownerId(), payout.amountFen(), "WITHDRAW_RELEASE", id);
        }
        FundFlow.WITHDRAWAL.change(store, id, "PROCESSING", next, payout.amountFen(), "SAGA", null);
    }
}
