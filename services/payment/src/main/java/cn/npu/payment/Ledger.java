package cn.npu.payment;

import java.sql.Timestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import static cn.npu.payment.Store.conflict;

/** A posting stores both sides with a single positive amount, in the caller's transaction.
 * AVAILABLE and FROZEN are subaccounts of owner_id. CLEARING and EXTERNAL are shared.
 */
final class Ledger {
    private Ledger() {}

    record Accounts(String debit, String credit) {}

    static Accounts accounts(String kind) {
        return switch (kind) {
            case "DEMO_TOPUP" -> new Accounts("EXTERNAL", "AVAILABLE");
            case "INCOME", "REFUND_CREDIT" -> new Accounts("CLEARING", "AVAILABLE");
            case "PAYMENT_DEBIT", "REFUND_HOLD", "WITHDRAW_HOLD" -> new Accounts("AVAILABLE", "FROZEN");
            case "PAYMENT_RELEASE", "REFUND_RELEASE", "WITHDRAW_RELEASE" -> new Accounts("FROZEN", "AVAILABLE");
            case "PAYMENT_CAPTURE", "REFUND_CAPTURE" -> new Accounts("FROZEN", "CLEARING");
            case "WITHDRAW_CAPTURE" -> new Accounts("FROZEN", "EXTERNAL");
            // Single-step debits imported from the original database.
            case "PAYMENT", "REFUND_DEBIT" -> new Accounts("AVAILABLE", "CLEARING");
            default -> null;
        };
    }

    static void post(JdbcTemplate db, long owner, long delta, String kind, String ref, Timestamp at) {
        Accounts pair = accounts(kind);
        if (pair == null || delta == 0 || !"AVAILABLE".equals(delta > 0 ? pair.credit() : pair.debit())) {
            throw new IllegalArgumentException("Invalid available-balance entry: " + kind);
        }
        long amount = Math.absExact(delta);
        if ("FROZEN".equals(pair.credit())) {
            db.update("""
                    INSERT INTO fund_holds(owner_id,kind,reference_id,amount_fen,status,created_at)
                    VALUES(?,?,?,?,'HELD',?)
                    """, owner, kind, ref, amount, at);
        } else if ("FROZEN".equals(pair.debit())) {
            String hold = switch (kind) {
                case "PAYMENT_RELEASE" -> "PAYMENT_DEBIT";
                case "REFUND_RELEASE" -> "REFUND_HOLD";
                case "WITHDRAW_RELEASE" -> "WITHDRAW_HOLD";
                default -> throw new IllegalArgumentException("Invalid release: " + kind);
            };
            finish(db, owner, hold, ref, amount, "RELEASED");
        }
        journal(db, owner, kind, ref, pair, amount, at);
    }

    static void capture(JdbcTemplate db, long owner, String hold, String ref, long amount) {
        String kind = switch (hold) {
            case "PAYMENT_DEBIT" -> "PAYMENT_CAPTURE";
            case "REFUND_HOLD" -> "REFUND_CAPTURE";
            case "WITHDRAW_HOLD" -> "WITHDRAW_CAPTURE";
            default -> throw new IllegalArgumentException("Invalid hold: " + hold);
        };
        finish(db, owner, hold, ref, amount, "CAPTURED");
        journal(db, owner, kind, ref, accounts(kind), amount, Store.now());
    }

    private static void finish(JdbcTemplate db, long owner, String hold, String ref, long amount, String status) {
        int changed = db.update("""
                UPDATE fund_holds SET status=?
                WHERE owner_id=? AND kind=? AND reference_id=? AND amount_fen=? AND status='HELD'
                """, status, owner, hold, ref, amount);
        conflict(changed == 1, "冻结记录已处理或与业务单不一致");
    }

    private static void journal(JdbcTemplate db, long owner, String kind, String ref, Accounts pair,
                                long amount, Timestamp at) {
        db.update("""
                INSERT INTO fund_journal(owner_id,kind,reference_id,debit_account,credit_account,amount_fen,created_at)
                VALUES(?,?,?,?,?,?,?)
                """, owner, kind, ref, pair.debit(), pair.credit(), amount, at);
    }

    // Run only in the V6 upgrade or a frozen legacy import. Reuse the online posting rules
    // in entry order, without mutating existing balances or replaying any business events.
    static void backfill(JdbcTemplate db) {
        record Entry(long id, long owner, long delta, String kind, String ref, Timestamp at, Long captured) {}
        long cursor = 0;
        while (true) {
            var rows = db.query("""
                    SELECT e.id, e.owner_id, e.delta_fen, e.kind, e.reference_id, e.created_at,
                           COALESCE(p.amount_fen, r.amount_fen, w.amount_fen) AS captured
                    FROM entries e
                    LEFT JOIN payments p ON e.kind='PAYMENT_DEBIT' AND p.id=e.reference_id AND p.status='SUCCESS'
                    LEFT JOIN refunds r ON e.kind='REFUND_HOLD' AND r.id=e.reference_id AND r.status='SUCCESS'
                    LEFT JOIN withdrawals w ON e.kind='WITHDRAW_HOLD' AND w.id=e.reference_id AND w.status='PAID'
                    LEFT JOIN fund_journal j ON j.owner_id=e.owner_id AND j.kind=e.kind AND j.reference_id=e.reference_id
                    WHERE e.id>? AND j.reference_id IS NULL ORDER BY e.id LIMIT 500
                    """, (rs, i) -> new Entry(rs.getLong("id"), rs.getLong("owner_id"), rs.getLong("delta_fen"),
                        rs.getString("kind"), rs.getString("reference_id"), rs.getTimestamp("created_at"),
                        rs.getObject("captured", Long.class)), cursor);
            if (rows.isEmpty()) return;
            for (var entry : rows) {
                post(db, entry.owner(), entry.delta(), entry.kind(), entry.ref(), entry.at());
                if (entry.captured() != null) {
                    capture(db, entry.owner(), entry.kind(), entry.ref(), entry.captured());
                }
                cursor = entry.id();
            }
        }
    }
}
