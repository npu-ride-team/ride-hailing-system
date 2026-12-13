package cn.npu.payment;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/finance")
class FinanceReportsApi {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final Store store;
    private final Peers peers;
    private final ItemReconciliation reconciliation;

    FinanceReportsApi(Store store, Peers peers, ItemReconciliation reconciliation) {
        this.store = store;
        this.peers = peers;
        this.reconciliation = reconciliation;
    }

    record Daily(LocalDate date, long incomeFen, long refundedFen, long paymentCount, long refundCount) {
        Daily add(long income, long refund) {
            return new Daily(date, Math.addExact(incomeFen, income), Math.addExact(refundedFen, refund),
                    paymentCount + (income != 0 ? 1 : 0), refundCount + (refund != 0 ? 1 : 0));
        }
    }

    @GetMapping("/reports/daily")
    List<Daily> daily(@RequestHeader("Authorization") String bearer,
                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
                      @RequestParam(defaultValue = "7") int days) {
        peers.identity(bearer).require("ADMIN");
        LocalDate last = end == null ? LocalDate.now(ZONE) : end;
        Store.require(days >= 1 && days <= 31 && last.getYear() >= 2000 && last.getYear() <= 2099,
                HttpStatus.BAD_REQUEST, "请选择 2000 至 2099 年之间的日期和 1 至 31 天的统计周期");
        LocalDate first = last.minusDays(days - 1L);
        var result = new LinkedHashMap<LocalDate, Daily>();
        first.datesUntil(last.plusDays(1)).forEach(day -> result.put(day, new Daily(day, 0, 0, 0, 0)));
        Timestamp start = Timestamp.from(first.atStartOfDay(ZONE).toInstant());
        Timestamp stop = Timestamp.from(last.plusDays(1).atStartOfDay(ZONE).toInstant());
        // Same settlement basis as the driver summary. A late confirmation belongs to the
        // posting day, not the original request day. Read both streams in a single snapshot.
        store.db.query("""
                SELECT created_at AS posted, delta_fen AS income, 0 AS refunded FROM entries
                 WHERE kind='INCOME' AND created_at>=? AND created_at<?
                UNION ALL
                SELECT settled_at, 0, amount_fen FROM refunds
                 WHERE status='SUCCESS' AND settled_at>=? AND settled_at<?
                """, (RowCallbackHandler) row -> {
            var date = row.getTimestamp("posted").toInstant().atZone(ZONE).toLocalDate();
            result.put(date, result.get(date).add(row.getLong("income"), row.getLong("refunded")));
        }, start, stop, start, stop);
        return List.copyOf(result.values());
    }

    @GetMapping("/withdrawals/{id}/timeline")
    List<Map<String, Object>> timeline(@RequestHeader("Authorization") String bearer, @PathVariable String id) {
        var actor = peers.identity(bearer);
        actor.require("DRIVER");
        // Do not reveal the presence of somebody else's request, account label or reviewer ID.
        store.one("SELECT id FROM withdrawals WHERE id=? AND owner_id=?", id, actor.id());
        return store.all("""
                SELECT from_status, to_status, source, created_at FROM fund_audit
                WHERE operation='WITHDRAWAL' AND reference_id=? ORDER BY id
                """, id);
    }

    record Incidents(List<Map<String, Object>> records, ItemReconciliation.Report differences) {}

    @GetMapping("/incidents")
    Incidents incidents(@RequestHeader("Authorization") String bearer,
                        @RequestParam(required = false) Long orderId) {
        peers.identity(bearer).require("ADMIN");
        Store.require(orderId == null || orderId > 0, HttpStatus.BAD_REQUEST, "订单号应为正整数");
        // Include events that have actually failed. A normal first delivery is not an incident.
        var records = store.all("""
                SELECT * FROM (
                  SELECT order_id, 'PAYMENT' AS kind, id AS reference_id, amount_fen, status, created_at, 0 AS attempts
                  FROM payments WHERE status IN ('UNKNOWN','FAILED')
                  UNION ALL
                  SELECT order_id, 'REFUND', id, amount_fen, status, created_at, 0
                  FROM refunds WHERE status IN ('PROCESSING','FAILED')
                  UNION ALL
                  SELECT order_id, event_type, event_id, amount_fen, state, created_at, attempts
                  FROM fund_events WHERE state='DEAD' OR (state='READY' AND attempts>0)
                ) AS issues
                """ + (orderId == null ? "" : " WHERE order_id=?") +
                " ORDER BY created_at DESC, reference_id LIMIT 100",
                orderId == null ? new Object[0] : new Object[]{orderId});
        return new Incidents(records, reconciliation.inspect(orderId));
    }
}
