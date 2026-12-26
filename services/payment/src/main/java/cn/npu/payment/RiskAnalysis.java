package cn.npu.payment;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Read-only review signals. No payout, posting or account decision is made by the model. */
@RestController
class RiskAnalysis {
    private final Peers peers;
    private final Store store;
    private final ItemReconciliation books;

    RiskAnalysis(Peers peers, Store store, ItemReconciliation books) {
        this.peers = peers;
        this.store = store;
        this.books = books;
    }

    record Event(String id, long owner, long fen, Instant at) {
    }

    record Alert(String referenceId, String title, long amountFen, String reason, String suggestion) {
    }

    record Report(int sampled, long differences, List<Alert> alerts) {
    }

    @GetMapping("/api/finance/risk-analysis")
    Report review(@RequestHeader("Authorization") String auth) {
        peers.identity(auth).require("ADMIN");
        Timestamp start = Timestamp.from(Instant.now().minusSeconds(86400));
        var refunds = sample("""
            SELECT r.id,p.passenger_id,r.amount_fen,r.created_at FROM refunds r
            JOIN payments p ON r.payment_id=p.id WHERE r.created_at>=?
            ORDER BY r.created_at DESC,r.id LIMIT 1000
            """, start);
        var withdrawals = sample("""
            SELECT id,owner_id,amount_fen,created_at FROM withdrawals WHERE created_at>=?
            ORDER BY created_at DESC,id LIMIT 1000
            """, start);
        var differences = books.inspect();
        var alerts = new ArrayList<Alert>();
        for (var diff : differences.items()) {
            String advice = DifferenceGuide.suggest(diff);
            alerts.add(new Alert(diff.referenceId(), diff.issue(), diff.actualFen(),
                diff.kind() + " 应记 " + diff.expectedFen() + " 分，实记 " + diff.actualFen() + " 分。", advice));
        }
        alerts.addAll(detect("退款", refunds));
        alerts.addAll(detect("提现", withdrawals));
        return new Report(refunds.size() + withdrawals.size(), differences.count(),
            alerts.stream().limit(100).toList());
    }

    private List<Event> sample(String sql, Timestamp start) {
        return store.db.query(sql,
            (rs, n) -> new Event(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getTimestamp(4).toInstant()), start);
    }

    // Reference distribution is fitted separately per type. An isolated extreme amount
    // cannot shift the median as it would a mean. Cold start uses only the burst check.
    static List<Alert> detect(String kind, List<Event> records) {
        if (records.isEmpty()) {
            return List.of();
        }
        double median = median(records.stream().mapToDouble(Event::fen).sorted().toArray());
        double mad = median(records.stream().mapToDouble(e -> Math.abs(e.fen() - median)).sorted().toArray());
        var results = new ArrayList<Alert>();
        var windows = new HashMap<Long, Deque<Event>>();
        var signalled = new HashSet<Long>();
        for (Event row : records.stream().sorted(Comparator.comparing(Event::at)).toList()) {
            var q = windows.computeIfAbsent(row.owner(), k -> new ArrayDeque<>());
            q.addLast(row);
            while (q.getFirst().at().isBefore(row.at().minusSeconds(600))) {
                q.removeFirst();
            }
            if (q.size() >= 4 && signalled.add(row.owner())) {
                results.add(new Alert(row.id(), "高频" + kind, row.fen(),
                    "同一账户 10 分钟内已有 " + q.size() + " 笔" + kind + "申请。", "比对申请号和时间，确认是多笔业务还是连续重试。"));
            }
            // A tightly clustered sample can otherwise flag a few fen of rounding noise.
            boolean extreme = row.fen() - median >= 1000
                && (mad > 0 ? 0.6745 * (row.fen() - median) / mad > 3.5 : row.fen() >= median * 3);
            if (records.size() >= 8 && extreme) {
                results.add(new Alert(row.id(), kind + "金额偏高", row.fen(),
                    "同类样本中位数 " + median + " 分，绝对偏差中位数 " + mad + " 分。", "比对原单上限、收支流水及审核记录。该提示不改变业务状态。"));
            }
        }
        return results;
    }

    private static double median(double[] sorted) {
        int mid = sorted.length / 2;
        return (sorted[(sorted.length - 1) / 2] + sorted[mid]) / 2;
    }
}
