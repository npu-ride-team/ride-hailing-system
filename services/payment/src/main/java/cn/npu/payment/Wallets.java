package cn.npu.payment;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static cn.npu.payment.Store.conflict;
import static cn.npu.payment.Store.id;
import static cn.npu.payment.Store.now;
import static cn.npu.payment.Store.number;

@Service
class Wallets {
    private final Store store;
    private final boolean payoutEnabled;

    Wallets(Store store, @Value("${funds.payout-enabled:false}") boolean payoutEnabled) {
        this.store = store;
        this.payoutEnabled = payoutEnabled;
    }

    @Transactional
    public Map<String, Object> wallet(long owner) {
        return store.wallet(owner);
    }

    @Transactional
    public Map<String, Object> account(long owner, String label) {
        var previous = store.wallet(owner).get("accountLabel");
        if (!label.equals(previous)) {
            FundFlow.audit(store, "ACCOUNT", Long.toString(owner), previous == null ? "UNBOUND" : "BOUND", "BOUND",
                null, "DRIVER", owner);
        }
        store.db.update("UPDATE wallets SET account_label=? WHERE owner_id=?", label, owner);
        return store.wallet(owner);
    }

    @Transactional
    public Map<String, Object> preference(long owner, String channel) {
        String previous = (String)store.wallet(owner).get("defaultChannel");
        if (!channel.equals(previous)) {
            FundFlow.audit(store, "PREFERENCE", Long.toString(owner), previous, channel, null, "PASSENGER", owner);
        }
        store.db.update("UPDATE wallets SET default_channel=? WHERE owner_id=?", channel, owner);
        return store.wallet(owner);
    }

    @Transactional
    public Map<String, Object> topup(long actor, Requests.Topup request) {
        long owner = request.ownerId();
        store.wallet(owner);
        var prior = store.all("SELECT * FROM topups WHERE owner_id=? AND request_key=?", owner, request.requestKey());
        if (!prior.isEmpty()) {
            var previous = prior.get(0);
            conflict(number(previous, "amountFen") == request.amountFen() && number(previous, "actorId") == actor,
                "同一充值请求的参数已变化");
            return previous;
        }
        var id = id();
        store.db.update("INSERT INTO topups(id,owner_id,amount_fen,actor_id,request_key) VALUES(?,?,?,?,?)", id, owner,
            request.amountFen(), actor, request.requestKey());
        store.move(owner, request.amountFen(), "DEMO_TOPUP", id);
        FundFlow.audit(store, "TOPUP", id, "NEW", "SUCCESS", request.amountFen(), "ADMIN", actor);
        return store.one("SELECT * FROM topups WHERE id=?", id);
    }

    @Transactional
    public Map<String, Object> withdraw(long owner, Requests.Withdrawal request) {
        var wallet = store.wallet(owner);
        var prior =
            store.all("SELECT * FROM withdrawals WHERE owner_id=? AND request_key=?", owner, request.requestKey());
        if (!prior.isEmpty()) {
            var previous = prior.get(0);
            conflict(number(previous, "amountFen") == request.amountFen()
                && previous.get("accountLabel").equals(request.accountLabel()), "同一提现请求的参数已变化");
            return previous;
        }
        conflict(request.accountLabel().equals(wallet.get("accountLabel")), "请选择本人已绑定的演示收款账户");
        var id = id();
        store.move(owner, -request.amountFen(), "WITHDRAW_HOLD", id);
        FundFlow.WITHDRAWAL.change(store, id, "NEW", "PENDING", request.amountFen(), "DRIVER", owner);
        store.db.update(
            "INSERT INTO withdrawals(id,owner_id,amount_fen,account_label,status,request_key,created_at) VALUES(?,?,?,?,'PENDING',?,?)",
            id, owner, request.amountFen(), request.accountLabel(), request.requestKey(), now());
        return store.one("SELECT * FROM withdrawals WHERE id=?", id);
    }

    @Transactional
    public Map<String, Object> review(String id, boolean approved, long reviewer) {
        var withdrawal = store.one("SELECT * FROM withdrawals WHERE id=? FOR UPDATE", id);
        String previous = (String)withdrawal.get("status");
        // A repeated approval must never stand in for a channel confirmation.
        if (approved && ("PROCESSING".equals(previous) || "PAID".equals(previous))) {
            return withdrawal;
        }
        String status = approved ? (payoutEnabled ? "PROCESSING" : "PAID") : "REJECTED";
        long owner = number(withdrawal, "ownerId");
        long amount = number(withdrawal, "amountFen");
        if (!FundFlow.WITHDRAWAL.change(store, id, previous, status, amount, "ADMIN", reviewer)) {
            return withdrawal;
        }
        if ("PROCESSING".equals(status)) {
            store.db.update("""
                INSERT INTO payout_sagas(withdrawal_id,state,next_attempt,updated_at)
                VALUES (?,'PENDING',CURRENT_TIMESTAMP(3),CURRENT_TIMESTAMP(3))
                """, id);
        } else {
            store.wallet(owner);
            if (approved) {
                store.capture(owner, "WITHDRAW_HOLD", id, amount);
            } else {
                store.move(owner, amount, "WITHDRAW_RELEASE", id);
            }
        }
        store.db.update("UPDATE withdrawals SET status=?,reviewer_id=? WHERE id=?", status, reviewer, id);
        return store.one("SELECT * FROM withdrawals WHERE id=?", id);
    }

    Map<String, Object> summary(long owner, LocalDate date) {
        var zone = ZoneId.of("Asia/Shanghai");
        Timestamp start = Timestamp.from(date.atStartOfDay(zone).toInstant()),
            end = Timestamp.from(date.plusDays(1).atStartOfDay(zone).toInstant());
        long income = store.count(
            "SELECT COALESCE(SUM(delta_fen),0) FROM entries WHERE owner_id=? AND kind='INCOME' AND created_at>=? AND created_at<?",
            owner, start, end);
        long refunded = store.count(
            "SELECT COALESCE(SUM(r.amount_fen),0) FROM refunds r JOIN payments p ON p.id=r.payment_id WHERE r.status='SUCCESS' AND p.driver_id=? AND r.settled_at>=? AND r.settled_at<?",
            owner, start, end);
        return Map.of("date", date, "incomeFen", income, "refundedFen", refunded, "netIncomeFen", income - refunded);
    }

    List<Map<String, Object>> differences() {
        return store.all(
            "SELECT w.owner_id,w.balance_fen,COALESCE(SUM(e.delta_fen),0) AS ledger_fen,w.balance_fen-COALESCE(SUM(e.delta_fen),0) AS difference_fen FROM wallets w LEFT JOIN entries e ON e.owner_id=w.owner_id GROUP BY w.owner_id,w.balance_fen HAVING w.balance_fen<>COALESCE(SUM(e.delta_fen),0) ORDER BY w.owner_id");
    }
}
