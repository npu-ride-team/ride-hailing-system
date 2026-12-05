package com.rh.notify.infra.persistence;

import com.rh.common.time.Times;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;

/** 投递记录：每个事件 × 每个目标一行，便于回答"这条消息到底推没推出去"。 */
@Repository
public class NotifyDeliveryRepository {

    private final JdbcTemplate jdbcTemplate;

    public NotifyDeliveryRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void upsertPending(String eventId, String userId, String role) {
        try {
            jdbcTemplate.update("""
                            INSERT INTO t_notify_delivery
                                (event_id, target_user_id, target_role, status, attempts, created_at)
                            VALUES (?, ?, ?, 'PENDING', 0, ?)
                            """,
                    eventId, userId, role, Times.toDb(Instant.now()));
        } catch (DuplicateKeyException ignored) {
            // 重复推送同一事件同一目标：保留首次记录，下面会覆盖状态
        }
    }

    public void mark(String eventId, String userId, String role, String status, String error) {
        jdbcTemplate.update("""
                        UPDATE t_notify_delivery
                        SET status = ?, attempts = attempts + 1, last_error = ?, sent_at = ?
                        WHERE event_id = ? AND target_user_id = ? AND target_role = ?
                        """,
                status, truncate(error), Times.toDb(Instant.now()), eventId, userId, role);
    }

    private String truncate(String error) {
        if (error == null) {
            return null;
        }
        return error.length() > 250 ? error.substring(0, 250) : error;
    }
}
