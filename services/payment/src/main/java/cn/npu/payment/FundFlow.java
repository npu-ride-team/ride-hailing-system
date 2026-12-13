package cn.npu.payment;

import java.util.Map;
import java.util.Set;
import static cn.npu.payment.Store.conflict;

/** State changes are checked after locking the order or withdrawal. */
enum FundFlow {
    PAYMENT(Map.of(
            "NEW", Set.of("SUCCESS", "UNKNOWN", "FAILED"),
            "UNKNOWN", Set.of("SUCCESS", "FAILED"))),
    REFUND(Map.of(
            "NEW", Set.of("PROCESSING"),
            "PROCESSING", Set.of("SUCCESS", "FAILED"))),
    WITHDRAWAL(Map.of(
            "NEW", Set.of("PENDING"),
            "PENDING", Set.of("PROCESSING", "PAID", "REJECTED"),
            "PROCESSING", Set.of("PAID", "FAILED")));

    private final Map<String, Set<String>> transitions;

    FundFlow(Map<String, Set<String>> transitions) {
        this.transitions = transitions;
    }

    boolean change(Store store, String reference, String previous, String next,
                   long amount, String source, Long actorId) {
        if (previous.equals(next)) return false;
        conflict(transitions.getOrDefault(previous, Set.of()).contains(next), "资金单据当前状态不允许此操作");
        audit(store, name(), reference, previous, next, amount, source, actorId);
        return true;
    }

    // Persist only structured facts. No passwords, bearer tokens or payee details.
    static void audit(Store store, String operation, String reference, String previous, String next,
                      Long amount, String source, Long actorId) {
        store.db.update("""
                INSERT INTO fund_audit(operation, reference_id, from_status, to_status, amount_fen,
                                       source, actor_id, created_at)
                VALUES (?,?,?,?,?,?,?,CURRENT_TIMESTAMP(3))
                """, operation, reference, previous, next, amount, source, actorId);
    }
}
