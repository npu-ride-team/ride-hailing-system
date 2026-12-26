package cn.npu.payment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ServiceMetrics {
    private final String token;
    private final RequestTrace trace;
    private final Store store;
    private final ReconcileJob reconciliation;

    ServiceMetrics(@Value("${D_MONITOR_TOKEN:}") String token, RequestTrace trace, Store store,
        ReconcileJob reconciliation) {
        this.token = token;
        this.trace = trace;
        this.store = store;
        this.reconciliation = reconciliation;
    }

    @GetMapping(value = "/internal/prometheus", produces = "text/plain;version=0.0.4;charset=utf-8")
    ResponseEntity<String> scrape(@RequestHeader(value = "Authorization", defaultValue = "") String auth) {
        if (token.isBlank() || token.length() < 32) {
            return ResponseEntity.notFound().build();
        }
        if (!MessageDigest.isEqual(("Bearer " + token).getBytes(StandardCharsets.UTF_8),
            auth.getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(401).build();
        }
        var since = Timestamp.from(Instant.now().minusSeconds(900));
        var run = reconciliation.report();
        var out = new StringBuilder();
        out.append("d_http_server_errors_total ").append(trace.metrics().get("serverErrors")).append('\n');
        var counts = store.db.queryForList("""
            SELECT status,COUNT(*) AS n FROM payments WHERE created_at>=? GROUP BY status
            """, since);
        for (String state : java.util.List.of("SUCCESS", "FAILED", "UNKNOWN")) {
            long number = counts.stream().filter(row -> state.equals(row.get("status")))
                .mapToLong(row -> ((Number)row.get("n")).longValue()).sum();
            out.append("d_payments_window{state=\"").append(state).append("\"} ").append(number).append('\n');
        }
        out.append("d_events_pending ").append(store.count("SELECT COUNT(*) FROM fund_events WHERE state<>'SENT'"))
            .append('\n');
        out.append("d_events_dead ").append(store.count("SELECT COUNT(*) FROM fund_events WHERE state='DEAD'"))
            .append('\n');
        if (run.containsKey("checkedAt")) {
            out.append("d_reconciliation_timestamp_seconds ")
                .append(Instant.parse(run.get("checkedAt").toString()).getEpochSecond()).append('\n');
            out.append("d_reconciliation_mismatches ")
                .append(((Number)run.get("items")).longValue() + ((Number)run.get("accounts")).longValue())
                .append('\n');
        }
        return ResponseEntity.ok(out.toString());
    }
}
