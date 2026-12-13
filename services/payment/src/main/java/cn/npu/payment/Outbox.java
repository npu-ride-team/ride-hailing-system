package cn.npu.payment;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import static cn.npu.payment.Store.conflict;

@Component
class Outbox {
    private static final Logger log = LoggerFactory.getLogger(Outbox.class);
    private static final int MAX_FAILURES = 8;
    private static final String OWNED = """
            WHERE event_id=? AND state='READY' AND lease_token=? AND next_attempt>CURRENT_TIMESTAMP(3)
            """;
    private final Store store;
    private final Peers peers;
    private final TransactionTemplate tx;
    private final int leaseSeconds;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Event(String eventId, String eventType, long orderId, String paymentId,
                 String refundId, long amountFen, String occurredAt) {}

    private record Lease(String token, int attempts, Event event) {}

    Outbox(Store store, Peers peers, TransactionTemplate tx, Migrations migrations,
           @Value("${outbox.lease-seconds}") int leaseSeconds) {
        if (leaseSeconds < 1) throw new IllegalArgumentException("outbox.lease-seconds must be positive");
        this.store = store;
        this.peers = peers;
        this.tx = tx;
        this.leaseSeconds = leaseSeconds;
    }

    @Scheduled(fixedDelayString="${outbox.delay}", initialDelayString="${outbox.delay}")
    void deliver() {
        List<String> due = store.db.queryForList("""
                SELECT event_id FROM fund_events WHERE state='READY' AND next_attempt<=CURRENT_TIMESTAMP(3)
                ORDER BY next_attempt,event_id LIMIT 20
                """, String.class);
        for (String id : due) {
            Lease lease = tx.execute(status -> claim(id));
            if (lease != null) publish(lease);
        }
    }

    private Lease claim(String id) {
        String token = UUID.randomUUID().toString();
        int claimed = store.db.update("""
                UPDATE fund_events
                SET lease_token=?,next_attempt=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(3))
                WHERE event_id=? AND state='READY' AND next_attempt<=CURRENT_TIMESTAMP(3)
                """, token, leaseSeconds, id);
        if (claimed == 0) return null;
        return store.db.queryForObject("""
                SELECT event_id,event_type,order_id,payment_id,refund_id,amount_fen,created_at,attempts
                FROM fund_events WHERE event_id=?
                """, (row, index) -> new Lease(token, row.getInt("attempts"), new Event(
                    id, row.getString("event_type"), row.getLong("order_id"), row.getString("payment_id"),
                    row.getString("refund_id"), row.getLong("amount_fen"),
                    row.getTimestamp("created_at").toInstant().toString())), id);
    }

    private void publish(Lease lease) {
        Event event = lease.event();
        try {
            peers.publish(event);
        } catch (RuntimeException failure) {
            retry(lease);
            return;
        }
        // A late response from an expired lease cannot acknowledge a later worker's attempt.
        int updated = store.db.update("""
                UPDATE fund_events SET state='SENT',attempts=attempts+1,lease_token=NULL,last_error=NULL
                """ + OWNED, event.eventId(), lease.token());
        if (updated == 1) {
            log.info("fund_event_sent event={} order={} payment={}", event.eventId(), event.orderId(), event.paymentId());
        }
    }

    private void retry(Lease lease) {
        int failures = lease.attempts() + 1;
        String state = failures >= MAX_FAILURES ? "DEAD" : "READY";
        long ceilingMs = 1000L << Math.min(failures, 6);
        long delayMs = ThreadLocalRandom.current().nextLong(ceilingMs / 2, ceilingMs + 1);
        int updated = store.db.update("""
                UPDATE fund_events SET attempts=?,state=?,lease_token=NULL,last_error='RECEIVER_UNAVAILABLE',
                    next_attempt=TIMESTAMPADD(MICROSECOND,?,CURRENT_TIMESTAMP(3))
                """ + OWNED, failures, state, delayMs * 1000, lease.event().eventId(), lease.token());
        if (updated == 1) {
            log.warn("fund_event_delivery event={} order={} attempt={} state={}",
                    lease.event().eventId(), lease.event().orderId(), failures, state);
        }
    }

    void replay(String id) {
        replay(id, null);
    }

    void replay(String id, Long admin) {
        tx.executeWithoutResult(status -> {
            var event = store.one("SELECT state,amount_fen FROM fund_events WHERE event_id=? FOR UPDATE", id);
            resetDelivery(id);
            FundFlow.audit(store, "REPLAY", id, (String)event.get("state"), "READY",
                    Store.number(event, "amountFen"), "ADMIN", admin);
        });
    }

    private void resetDelivery(String id) {
        int updated = store.db.update("""
                UPDATE fund_events SET state='READY',attempts=0,next_attempt=CURRENT_TIMESTAMP(3),
                    lease_token=NULL,last_error=NULL WHERE event_id=? AND state IN ('READY','DEAD')
                    AND (lease_token IS NULL OR next_attempt<=CURRENT_TIMESTAMP(3))
                """, id);
        conflict(updated == 1, "仅可重放未被投递进程领取的待发或失败事件");
    }

    Map<String,Object> operations() {
        return Map.of(
            "pending", store.count("SELECT COUNT(*) FROM fund_events WHERE state='READY'"),
            "inFlight", store.count("SELECT COUNT(*) FROM fund_events WHERE state='READY' AND lease_token IS NOT NULL AND next_attempt>CURRENT_TIMESTAMP(3)"),
            "dead", store.count("SELECT COUNT(*) FROM fund_events WHERE state='DEAD'"),
            "sent", store.count("SELECT COUNT(*) FROM fund_events WHERE state='SENT'"),
            "unknown", store.count("SELECT COUNT(*) FROM payments WHERE status='UNKNOWN'"),
            "processingRefunds", store.count("SELECT COUNT(*) FROM refunds WHERE status='PROCESSING'"),
            "events", store.all("""
                    SELECT event_id,event_type,order_id,state,attempts,next_attempt,last_error
                    FROM fund_events WHERE state<>'SENT' ORDER BY next_attempt LIMIT 100
                    """));
    }
}
