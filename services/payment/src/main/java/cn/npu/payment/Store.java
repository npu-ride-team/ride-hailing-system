package cn.npu.payment;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class Store {
    final JdbcTemplate db;

    Store(JdbcTemplate db) {
        this.db = db;
    }

    static Timestamp now() {
        return Timestamp.from(Instant.now());
    }

    static String id() {
        return UUID.randomUUID().toString();
    }

    static void require(boolean ok, HttpStatus status, String message) {
        if (!ok) {
            throw new ResponseStatusException(status, message);
        }
    }

    static void conflict(boolean ok, String message) {
        require(ok, HttpStatus.CONFLICT, message);
    }

    static long number(Map<String, Object> row, String key) {
        return ((Number)row.get(key)).longValue();
    }

    List<Map<String, Object>> all(String sql, Object... args) {
        return db.query(sql, (rs, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            var columns = rs.getMetaData();
            for (int i = 1; i <= columns.getColumnCount(); i++) {
                String[] words = columns.getColumnLabel(i).toLowerCase(Locale.ROOT).split("_");
                StringBuilder key = new StringBuilder(words[0]);
                for (int j = 1; j < words.length; j++) {
                    key.append(Character.toUpperCase(words[j].charAt(0))).append(words[j].substring(1));
                }
                row.put(key.toString(), rs.getObject(i));
            }
            return row;
        }, args);
    }

    Map<String, Object> one(String sql, Object... args) {
        var rows = all(sql, args);
        require(!rows.isEmpty(), HttpStatus.NOT_FOUND, "记录不存在");
        return rows.get(0);
    }

    long count(String sql, Object... args) {
        return db.queryForObject(sql, Long.class, args);
    }

    void lockOrder(long order) {
        db.update("INSERT INTO order_locks(order_id) VALUES(?) ON DUPLICATE KEY UPDATE order_id=order_id", order);
        db.queryForObject("SELECT order_id FROM order_locks WHERE order_id=? FOR UPDATE", Long.class, order);
    }

    private Map<String, Object> lockWallet(long owner) {
        db.update("INSERT INTO wallets(owner_id) VALUES(?) ON DUPLICATE KEY UPDATE owner_id=owner_id", owner);
        return one("SELECT * FROM wallets WHERE owner_id=? FOR UPDATE", owner);
    }

    Map<String, Object> wallet(long owner) {
        var wallet = lockWallet(owner);
        var holds = one("""
            SELECT COALESCE(SUM(amount_fen),0) AS frozen_fen,
                   COALESCE(SUM(CASE WHEN kind='WITHDRAW_HOLD' THEN amount_fen ELSE 0 END),0) AS withdrawal_frozen_fen
            FROM fund_holds WHERE owner_id=? AND status='HELD'
            """, owner);
        long frozen = number(holds, "frozenFen");
        wallet.put("frozenFen", frozen);
        wallet.put("withdrawalFrozenFen", number(holds, "withdrawalFrozenFen"));
        wallet.put("totalFen", Math.addExact(number(wallet, "balanceFen"), frozen));
        return wallet;
    }

    void lockPair(long a, long b) {
        lockWallet(Math.min(a, b));
        if (a != b) {
            lockWallet(Math.max(a, b));
        }
    }

    void move(long owner, long delta, String kind, String reference) {
        conflict(db.update("UPDATE wallets SET balance_fen=balance_fen+? WHERE owner_id=? AND balance_fen+?>=0", delta,
            owner, delta) == 1, "可用余额不足");
        var at = now();
        db.update("INSERT INTO entries(owner_id,delta_fen,kind,reference_id,created_at) VALUES(?,?,?,?,?)", owner,
            delta, kind, reference, at);
        Ledger.post(db, owner, delta, kind, reference, at);
    }

    void capture(long owner, String kind, String reference, long amount) {
        Ledger.capture(db, owner, kind, reference, amount);
    }

    void event(String type, long order, String payment, String refund, long amount) {
        var time = now();
        db.update(
            "INSERT INTO fund_events(event_id,event_type,order_id,payment_id,refund_id,amount_fen,created_at,state,next_attempt) VALUES(?,?,?,?,?,?,?,'READY',CURRENT_TIMESTAMP(3))",
            id(), type, order, payment, refund, amount, time);
    }
}
