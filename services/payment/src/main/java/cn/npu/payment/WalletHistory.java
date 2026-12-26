package cn.npu.payment;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static cn.npu.payment.Store.require;
import static org.springframework.http.HttpStatus.BAD_REQUEST;

@Service
@Transactional(readOnly = true)
class WalletHistory {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> KINDS = Set.of("INCOME", "DEMO_TOPUP", "PAYMENT", "PAYMENT_DEBIT",
        "PAYMENT_RELEASE", "PAYMENT_CAPTURE", "REFUND_HOLD", "REFUND_RELEASE", "REFUND_CAPTURE", "REFUND_DEBIT",
        "REFUND_CREDIT", "WITHDRAW_HOLD", "WITHDRAW_RELEASE", "WITHDRAW_CAPTURE");
    private static final Set<String> STATUSES = Set.of("PENDING", "PROCESSING", "PAID", "FAILED", "REJECTED");
    private static final String ID = "[a-zA-Z0-9_-]{1,36}";
    // Channel retries update the saga clock. Only entering PROCESSING starts the payout timer.
    private static final String OVERDUE = """
        w.status IN ('PENDING','PROCESSING') AND w.created_at <= ?
        AND (w.status='PENDING' OR NOT EXISTS (
            SELECT 1 FROM fund_audit a WHERE a.reference_id=w.id
            AND a.operation='WITHDRAWAL' AND a.to_status='PROCESSING' AND a.created_at > ?))
        """;
    private final Store store;
    private final int overdueMinutes;

    WalletHistory(Store store, @Value("${funds.withdrawal-overdue-minutes:30}") int overdueMinutes) {
        if (overdueMinutes < 1) {
            throw new IllegalArgumentException("提现超时时间必须为正数");
        }
        this.store = store;
        this.overdueMinutes = overdueMinutes;
    }

    record Entry(long id, String kind, String referenceId, long deltaFen, Instant createdAt) {
    }

    record LedgerPage(List<Entry> items, String nextCursor, LocalDate date, long balanceChangeFen) {
    }

    record Withdrawal(String id, long ownerId, String status, long amountFen, Instant createdAt) {
    }

    record Alerts(int minutes, long pending, long processing) {
    }

    record WithdrawalPage(List<Withdrawal> items, String nextCursor, Alerts alerts) {
    }

    public LedgerPage ledger(long owner, LocalDate date, String kind, String cursor, int size) {
        require(kind.isEmpty() || KINDS.contains(kind), BAD_REQUEST, "未知流水类型");
        require(date.getYear() >= 1970 && date.getYear() <= 9998, BAD_REQUEST, "业务日期超出范围");
        var start = Timestamp.from(date.atStartOfDay(ZONE).toInstant());
        var end = Timestamp.from(date.plusDays(1).atStartOfDay(ZONE).toInstant());
        String scope = " FROM entries w WHERE owner_id=? AND created_at>=? AND created_at<?";
        List<Object> args = new ArrayList<>(List.of(owner, start, end));
        String sql = "SELECT id,kind,reference_id,delta_fen,created_at" + scope;
        if (!kind.isEmpty()) {
            sql += " AND kind=?";
            args.add(kind);
        }
        sql += pageAfter(cursor, size, true, args);
        var rows = store.db.query(sql, (rs, n) -> new Entry(rs.getLong("id"), rs.getString("kind"),
            rs.getString("reference_id"), rs.getLong("delta_fen"), rs.getTimestamp("created_at").toInstant()),
            args.toArray());
        String next = null;
        if (rows.size() > size) {
            rows.remove(size);
            var last = rows.get(size - 1);
            next = last.createdAt().toEpochMilli() + ":" + last.id();
        }
        // The day's change in spendable balance includes holds/releases, regardless of the selected kind.
        long change = store.count("SELECT COALESCE(SUM(delta_fen),0)" + scope, owner, start, end);
        return new LedgerPage(rows, next, date, change);
    }

    public WithdrawalPage withdrawals(Peers.Actor actor, String status, String id, boolean overdue, String cursor,
        int size) {
        require(status.isEmpty() || STATUSES.contains(status), BAD_REQUEST, "未知提现状态");
        require(id.isEmpty() || id.matches(ID), BAD_REQUEST, "提现单号无效");
        var cutoff = Timestamp.from(Instant.now().minusSeconds(60L * overdueMinutes));
        var admin = "ADMIN".equals(actor.role());
        List<Object> args = new ArrayList<>();
        String sql = "SELECT id,owner_id,status,amount_fen,created_at FROM withdrawals w WHERE 1=1";
        if (!admin) {
            sql += " AND owner_id=?";
            args.add(actor.id());
        }
        if (!status.isEmpty()) {
            sql += " AND status=?";
            args.add(status);
        }
        if (!id.isEmpty()) {
            sql += " AND id=?";
            args.add(id);
        }
        if (overdue) {
            sql += " AND " + OVERDUE;
            args.add(cutoff);
            args.add(cutoff);
        }
        sql += pageAfter(cursor, size, false, args);
        var rows = store.db.query(sql, (rs, n) -> new Withdrawal(rs.getString("id"), rs.getLong("owner_id"),
            rs.getString("status"), rs.getLong("amount_fen"), rs.getTimestamp("created_at").toInstant()),
            args.toArray());
        String next = null;
        if (rows.size() > size) {
            rows.remove(size);
            var last = rows.get(size - 1);
            next = last.createdAt().toEpochMilli() + ":" + last.id();
        }
        return new WithdrawalPage(rows, next, admin ? alerts(cutoff) : null);
    }

    private Alerts alerts(Timestamp cutoff) {
        // Alerts cover the full queue, never only the displayed page or the current search.
        return store.db.queryForObject("""
            SELECT COUNT(CASE WHEN status='PENDING' THEN 1 END),
                   COUNT(CASE WHEN status='PROCESSING' THEN 1 END)
            FROM withdrawals w WHERE
            """ + OVERDUE, (rs, n) -> new Alerts(overdueMinutes, rs.getLong(1), rs.getLong(2)), cutoff, cutoff);
    }

    // Both tables have millisecond timestamps. The second key prevents skipping ties.
    private static String pageAfter(String cursor, int size, boolean numeric, List<Object> args) {
        require(size > 0 && size <= 100, BAD_REQUEST, "每页记录数须在 1 到 100 之间");
        String seek = "";
        if (!cursor.isEmpty()) {
            require(cursor.matches("[0-9]{1,13}:" + (numeric ? "[1-9][0-9]{0,18}" : ID)), BAD_REQUEST, "分页游标无效");
            String[] pair = cursor.split(":");
            var time = new Timestamp(Long.parseLong(pair[0]));
            args.add(time);
            args.add(time);
            try {
                args.add(numeric ? Long.valueOf(pair[1]) : pair[1]);
            } catch (NumberFormatException ex) {
                throw new ResponseStatusException(BAD_REQUEST, "分页游标无效");
            }
            seek = " AND (w.created_at<? OR (w.created_at=? AND w.id<?))";
        }
        args.add(size + 1);
        return seek + " ORDER BY w.created_at DESC,w.id DESC LIMIT ?";
    }
}
