package cn.npu.payment;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Compare business documents and all three books in the same database snapshot. */
@Service
class ItemReconciliation {
    private static final int SAMPLE_SIZE = 100;
    private final JdbcTemplate db;

    ItemReconciliation(JdbcTemplate db) {
        this.db = db;
    }

    record Difference(String kind, String referenceId, long ownerId, Long orderId, long expectedFen, long actualFen,
        long differenceFen, String issue) {
    }

    record Report(long count, List<Difference> items) {
    }

    // Old monolith refunds debited the driver directly. New refunds, including
    // those against imported payments, go through a hold and then capture/release.
    private static final String CHECK = """
        WITH refund_source AS (
            SELECT r.id, r.order_id, r.amount_fen, r.status, p.driver_id, p.passenger_id, p.channel,
                   CASE WHEN p.outcome='LEGACY' AND r.status='SUCCESS' AND EXISTS (
                       SELECT 1 FROM entries e WHERE e.owner_id=p.driver_id
                         AND e.kind='REFUND_DEBIT' AND e.reference_id=r.id
                   ) THEN 1 ELSE 0 END AS direct_debit
            FROM refunds r JOIN payments p ON p.id=r.payment_id
        ), expected AS (
            SELECT driver_id AS owner_id, 'INCOME' AS kind, id AS reference_id, order_id,
                   amount_fen AS delta_fen, NULL AS hold_state FROM payments WHERE status='SUCCESS'
            UNION ALL
            SELECT passenger_id, 'PAYMENT', id, order_id, -amount_fen, NULL
            FROM payments WHERE channel='BALANCE' AND outcome='LEGACY' AND status='SUCCESS'
            UNION ALL
            SELECT passenger_id, 'PAYMENT_DEBIT', id, order_id, -amount_fen,
                   CASE status WHEN 'SUCCESS' THEN 'CAPTURED' WHEN 'FAILED' THEN 'RELEASED' ELSE 'HELD' END
            FROM payments WHERE channel='BALANCE' AND outcome IN ('SUCCESS','UNKNOWN')
            UNION ALL
            SELECT passenger_id, 'PAYMENT_RELEASE', id, order_id, amount_fen, NULL
            FROM payments WHERE channel='BALANCE' AND outcome='UNKNOWN' AND status='FAILED'
            UNION ALL
            SELECT passenger_id, 'PAYMENT_CAPTURE', id, order_id, amount_fen, NULL
            FROM payments WHERE channel='BALANCE' AND outcome<>'LEGACY' AND status='SUCCESS'
            UNION ALL
            SELECT driver_id, 'REFUND_DEBIT', id, order_id, -amount_fen, NULL
            FROM refund_source WHERE direct_debit=1
            UNION ALL
            SELECT driver_id, 'REFUND_HOLD', id, order_id, -amount_fen,
                   CASE status WHEN 'SUCCESS' THEN 'CAPTURED' WHEN 'FAILED' THEN 'RELEASED' ELSE 'HELD' END
            FROM refund_source WHERE direct_debit=0
            UNION ALL
            SELECT driver_id, 'REFUND_RELEASE', id, order_id, amount_fen, NULL
            FROM refund_source WHERE status='FAILED'
            UNION ALL
            SELECT driver_id, 'REFUND_CAPTURE', id, order_id, amount_fen, NULL
            FROM refund_source WHERE direct_debit=0 AND status='SUCCESS'
            UNION ALL
            SELECT passenger_id, 'REFUND_CREDIT', id, order_id, amount_fen, NULL
            FROM refund_source WHERE channel='BALANCE' AND status='SUCCESS'
            UNION ALL
            SELECT owner_id, 'WITHDRAW_HOLD', id, NULL, -amount_fen,
                   CASE WHEN status='PAID' THEN 'CAPTURED'
                        WHEN status IN ('REJECTED','FAILED') THEN 'RELEASED' ELSE 'HELD' END
            FROM withdrawals
            UNION ALL
            SELECT owner_id, 'WITHDRAW_RELEASE', id, NULL, amount_fen, NULL
            FROM withdrawals WHERE status IN ('REJECTED','FAILED')
            UNION ALL
            SELECT owner_id, 'WITHDRAW_CAPTURE', id, NULL, amount_fen, NULL FROM withdrawals WHERE status='PAID'
            UNION ALL
            SELECT owner_id, 'DEMO_TOPUP', id, NULL, amount_fen, NULL FROM topups
        ), facts AS (
            SELECT owner_id, kind, reference_id, order_id, delta_fen AS expected_fen, hold_state,
                   NULL AS entry_fen, NULL AS journal_fen, NULL AS debit, NULL AS credit,
                   NULL AS hold_fen, NULL AS actual_state FROM expected
            UNION ALL
            SELECT owner_id, kind, reference_id, NULL, NULL, NULL,
                   delta_fen, NULL, NULL, NULL, NULL, NULL FROM entries
            UNION ALL
            SELECT owner_id, kind, reference_id, NULL, NULL, NULL,
                   NULL, amount_fen, debit_account, credit_account, NULL, NULL FROM fund_journal
            UNION ALL
            SELECT owner_id, kind, reference_id, NULL, NULL, NULL,
                   NULL, NULL, NULL, NULL, amount_fen, status FROM fund_holds
        )
        SELECT owner_id, kind, reference_id, MAX(order_id) AS order_id, MAX(expected_fen) AS expected_fen,
               MAX(hold_state) AS hold_state, MAX(entry_fen) AS entry_fen, MAX(journal_fen) AS journal_fen,
               MAX(debit) AS debit, MAX(credit) AS credit, MAX(hold_fen) AS hold_fen, MAX(actual_state) AS actual_state
        FROM facts GROUP BY owner_id, kind, reference_id ORDER BY owner_id, kind, reference_id
        """;

    Report inspect() {
        return inspect(null);
    }

    // Apply the order filter before the display limit so older errors remain searchable.
    Report inspect(Long orderId) {
        return db.query(CHECK, rows -> {
            var items = new ArrayList<Difference>();
            long count = 0;
            while (rows.next()) {
                if (orderId != null && !orderId.equals(rows.getObject("order_id", Long.class))) {
                    continue;
                }
                Difference problem = compare(rows);
                if (problem != null) {
                    count++;
                    if (items.size() < SAMPLE_SIZE) {
                        items.add(problem);
                    }
                }
            }
            return new Report(count, items);
        });
    }

    // Each book enforces a unique (owner, kind, reference) key. Report the
    // first broken invariant per key, including unexpected or misrouted rows.
    private static Difference compare(ResultSet row) throws SQLException {
        String kind = row.getString("kind");
        Long expected = row.getObject("expected_fen", Long.class);
        Long entry = row.getObject("entry_fen", Long.class);
        Long posted = row.getObject("journal_fen", Long.class);
        Long held = row.getObject("hold_fen", Long.class);
        if (expected == null) {
            if (entry != null) {
                return issue(row, 0, entry, "多余流水");
            }
            if (posted != null) {
                return issue(row, 0, posted, "多余分录");
            }
            return issue(row, 0, held, "多余冻结记录");
        }
        // Capture consumes a hold without reducing the available balance twice.
        if (kind.endsWith("_CAPTURE")) {
            if (entry != null) {
                return issue(row, 0, entry, "多余流水");
            }
        } else {
            if (entry == null) {
                return issue(row, expected, 0, "缺少流水");
            }
            if (!entry.equals(expected)) {
                return issue(row, expected, entry, "流水金额不符");
            }
        }
        long amount = Math.abs(expected);
        if (posted == null) {
            return issue(row, amount, 0, "缺少分录");
        }
        if (posted != amount) {
            return issue(row, amount, posted, "分录金额不符");
        }
        var accounts = Ledger.accounts(kind);
        if (!accounts.debit().equals(row.getString("debit")) || !accounts.credit().equals(row.getString("credit"))) {
            return issue(row, amount, posted, "分录借贷账户不符");
        }
        String state = row.getString("hold_state");
        if (state == null) {
            return held == null ? null : issue(row, 0, held, "多余冻结记录");
        }
        if (held == null) {
            return issue(row, amount, 0, "缺少冻结记录");
        }
        if (held != amount) {
            return issue(row, amount, held, "冻结金额不符");
        }
        if (!state.equals(row.getString("actual_state"))) {
            return issue(row, amount, held, "冻结状态不符");
        }
        return null;
    }

    private static Difference issue(ResultSet row, long expected, long actual, String issue) throws SQLException {
        return new Difference(row.getString("kind"), row.getString("reference_id"), row.getLong("owner_id"),
            row.getObject("order_id", Long.class), expected, actual, actual - expected, issue);
    }
}
