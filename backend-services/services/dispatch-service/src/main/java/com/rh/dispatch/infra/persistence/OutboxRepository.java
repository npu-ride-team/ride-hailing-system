package com.rh.dispatch.infra.persistence;

import com.rh.common.time.Times;
import com.rh.dispatch.domain.event.OutboxEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 发件箱持久化（INV-06：数据库提交与消息发送是两个动作）。
 *
 * <p>使用 {@code FOR UPDATE SKIP LOCKED} 抢占待发送事件，多实例部署时不会重复发送同一条。</p>
 */
@Repository
public class OutboxRepository {

    private final JdbcTemplate jdbcTemplate;

    public OutboxRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    private static final RowMapper<OutboxEvent> MAPPER = (rs, rowNum) -> new OutboxEvent(
            rs.getLong("id"),
            rs.getString("event_id"),
            rs.getString("destination"),
            rs.getString("event_type"),
            rs.getString("aggregate_id"),
            (Long) rs.getObject("aggregate_version", Long.class),
            rs.getString("payload"),
            rs.getString("status"),
            rs.getInt("retry_count"),
            Times.fromDb(rs.getObject("next_retry_at", LocalDateTime.class)));

    public void insert(OutboxEvent event) {
        jdbcTemplate.update("""
                        INSERT INTO t_event_outbox
                            (event_id, destination, event_type, aggregate_id, aggregate_version,
                             payload, status, retry_count, next_retry_at, trace_id, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, 'NEW', 0, ?, ?, ?)
                        """,
                event.eventId(), event.destination(), event.eventType(), event.aggregateId(),
                event.aggregateVersion(), event.payloadJson(), Times.toDb(event.nextRetryAt()),
                com.rh.common.trace.TraceContext.traceId(), Times.toDb(Instant.now()));
    }

    public List<OutboxEvent> lockPending(int limit, Instant now) {
        return jdbcTemplate.query("""
                SELECT * FROM t_event_outbox
                WHERE status = 'NEW' AND next_retry_at <= ?
                ORDER BY id
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """, MAPPER, Times.toDb(now), limit);
    }

    public void markSending(List<Long> ids, Instant lockedUntil) {
        if (ids.isEmpty()) {
            return;
        }
        String placeholders = String.join(",", ids.stream().map(id -> "?").toList());
        List<Object> args = new java.util.ArrayList<>();
        args.add("SENDING");
        args.add(Times.toDb(lockedUntil));
        args.addAll(ids);
        jdbcTemplate.update(
                "UPDATE t_event_outbox SET status = ?, locked_until = ? WHERE id IN (" + placeholders + ")",
                args.toArray());
    }

    public void markSent(long id) {
        jdbcTemplate.update("""
                        UPDATE t_event_outbox
                        SET status = 'SENT', sent_at = ?, last_error = NULL
                        WHERE id = ?
                        """,
                Times.toDb(Instant.now()), id);
    }

    public void markFailed(long id, int retryCount, Instant nextRetryAt, String error) {
        jdbcTemplate.update("""
                        UPDATE t_event_outbox
                        SET status = 'NEW', retry_count = ?, next_retry_at = ?, last_error = ?
                        WHERE id = ?
                        """,
                retryCount, Times.toDb(nextRetryAt), truncate(error), id);
    }

    public void markDead(long id, String error) {
        jdbcTemplate.update("""
                        UPDATE t_event_outbox
                        SET status = 'DEAD', last_error = ?
                        WHERE id = ?
                        """,
                truncate(error), id);
    }

    /** 进程崩溃遗留的 SENDING 记录回收为 NEW。 */
    public int reclaimStuck(Instant now) {
        return jdbcTemplate.update("""
                        UPDATE t_event_outbox
                        SET status = 'NEW', locked_until = NULL
                        WHERE status = 'SENDING' AND locked_until IS NOT NULL AND locked_until < ?
                        """,
                Times.toDb(now));
    }

    public long countByStatus(String status) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_event_outbox WHERE status = ?", Long.class, status);
        return count == null ? 0L : count;
    }

    private String truncate(String error) {
        if (error == null) {
            return null;
        }
        return error.length() > 500 ? error.substring(0, 500) : error;
    }
}
