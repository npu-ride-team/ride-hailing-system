package cn.npu.dlab;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

@Component
class Inbox {
    static final String PAYMENT = "PAYMENT_SUCCEEDED", REFUND = "REFUND_SUCCEEDED";
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_-]{1,80}");

    record Fact(String eventId, String eventType, long orderId, String paymentId, String refundId, long amountFen,
        String occurredAt) {
        Fact {
            if (orderId <= 0 || amountFen <= 0 || !valid(eventId) || !valid(paymentId)
                || !(PAYMENT.equals(eventType) && refundId == null || REFUND.equals(eventType) && valid(refundId))) {
                throw new IllegalArgumentException("Invalid fund fact");
            }
            Instant.parse(occurredAt);
        }

        private static boolean valid(String id) {
            return id != null && ID.matcher(id).matches();
        }

        String factId() {
            return refundId == null ? paymentId : refundId;
        }

        boolean sameBusiness(Fact other) {
            return orderId == other.orderId && amountFen == other.amountFen && paymentId.equals(other.paymentId)
                && eventType.equals(other.eventType) && Objects.equals(refundId, other.refundId);
        }
    }

    record Delivery(String id, String payload) {
    }

    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    Inbox(JdbcTemplate db, ObjectMapper mapper) {
        this.db = db;
        this.mapper = mapper;
    }

    // Commit this insert before acknowledging RocketMQ. A duplicate must represent the same fact.
    void receive(byte[] payload) throws Exception {
        Fact fact = mapper.readValue(payload, Fact.class);
        try {
            db.update("""
                INSERT INTO d_inbox(event_id,fact_kind,fact_id,payment_id,order_id,payload,state)
                VALUES(?,?,?,?,?,?,'PENDING')
                """, fact.eventId(), fact.eventType(), fact.factId(), fact.paymentId(), fact.orderId(),
                mapper.writeValueAsString(fact));
        } catch (DuplicateKeyException duplicate) {
            var existing = db.queryForList("""
                SELECT payload FROM d_inbox WHERE event_id=? OR (fact_kind=? AND fact_id=?)
                """, String.class, fact.eventId(), fact.eventType(), fact.factId());
            if (existing.size() != 1) {
                throw duplicate;
            }
            Fact previous = mapper.readValue(existing.get(0), Fact.class);
            if (!previous.sameBusiness(fact) || (previous.eventId().equals(fact.eventId()) && !previous.equals(fact))) {
                throw new IllegalArgumentException("Inconsistent event");
            }
        }
    }

    List<Delivery> ready() {
        // A late payment unblocks earlier refunds. No consumer overwrites a simulated order snapshot.
        return db.query("""
            SELECT f.event_id, f.payload FROM d_inbox f
            WHERE f.state='PENDING' AND f.next_try<=CURRENT_TIMESTAMP(3) AND
                (f.fact_kind='PAYMENT_SUCCEEDED' OR EXISTS (
                    SELECT 1 FROM d_inbox p WHERE p.fact_kind='PAYMENT_SUCCEEDED'
                    AND p.fact_id=f.payment_id AND p.order_id=f.order_id AND p.state='SENT'))
            ORDER BY f.next_try,f.event_id LIMIT 20
            """, (rs, i) -> new Delivery(rs.getString(1), rs.getString(2)));
    }

    boolean claim(String id) {
        return db.update("""
            UPDATE d_inbox SET attempts=attempts+1, next_try=TIMESTAMPADD(SECOND,10,CURRENT_TIMESTAMP(3))
            WHERE event_id=? AND state='PENDING' AND next_try<=CURRENT_TIMESTAMP(3)
            """, id) == 1;
    }

    void sent(String id) {
        db.update("UPDATE d_inbox SET state='SENT' WHERE event_id=? AND state='PENDING'", id);
    }
}
