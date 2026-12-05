package com.rh.notify.infra.persistence;

import com.rh.common.time.Times;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;

/** 推送事件持久化：{@code event_id} 唯一 → 天然幂等。 */
@Repository
public class NotifyEventRepository {

    private final JdbcTemplate jdbcTemplate;

    public NotifyEventRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** @return true 首次接收；false 重复事件（调用方返回 replayed） */
    public boolean insert(String eventId, String eventType, String orderId, Long bizVersion,
                          String producer, String payloadJson, Instant occurredAt, Instant expiresAt) {
        try {
            jdbcTemplate.update("""
                            INSERT INTO t_notify_event
                                (event_id, event_type, order_id, biz_version, producer, payload, occurred_at, created_at, expires_at)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """,
                    eventId, eventType, orderId, bizVersion, producer, payloadJson,
                    Times.toDb(occurredAt), Times.toDb(Instant.now()), Times.toDb(expiresAt));
            return true;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    public long countAll() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_notify_event", Long.class);
        return count == null ? 0L : count;
    }

    public int purgeExpired(Instant now) {
        return jdbcTemplate.update("DELETE FROM t_notify_event WHERE expires_at < ?", Times.toDb(now));
    }
}
