package com.rh.dispatch.infra.persistence;

import com.rh.common.time.Times;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 司机在线区间。今日在线时长由区间与自然日的交集累加得出，
 * 不依赖"开始/结束各加一次"的计数方式（避免漏计正在进行的会话）。
 */
@Repository
public class OnlineDurationRepository {

    public record Session(String driverId, Instant startedAt, Instant endedAt) {
    }

    private final JdbcTemplate jdbcTemplate;

    public OnlineDurationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 打开一个在线会话；已有未结束会话时忽略（唯一索引 uk_driver_open 兜底）。 */
    public void open(String driverId, String sessionId, Instant startedAt) {
        jdbcTemplate.update("""
                        INSERT IGNORE INTO t_driver_online_duration
                            (driver_id, session_id, started_at, created_at)
                        VALUES (?, ?, ?, ?)
                        """,
                driverId, sessionId, Times.toDb(startedAt), Times.toDb(Instant.now()));
    }

    public void closeOpen(String driverId, Instant endedAt, String reason) {
        jdbcTemplate.update("""
                        UPDATE t_driver_online_duration
                        SET ended_at = ?,
                            duration_seconds = TIMESTAMPDIFF(SECOND, started_at, ?),
                            close_reason = ?
                        WHERE driver_id = ? AND ended_at IS NULL
                        """,
                Times.toDb(endedAt), Times.toDb(endedAt), reason, driverId);
    }

    public List<Session> findOverlapping(String driverId, Instant from, Instant to) {
        return jdbcTemplate.query("""
                        SELECT started_at, ended_at FROM t_driver_online_duration
                        WHERE driver_id = ?
                          AND started_at < ?
                          AND (ended_at IS NULL OR ended_at > ?)
                        ORDER BY started_at
                        """,
                (rs, rowNum) -> new Session(driverId,
                        Times.fromDb(rs.getObject("started_at", LocalDateTime.class)),
                        Times.fromDb(rs.getObject("ended_at", LocalDateTime.class))),
                driverId, Times.toDb(to), Times.toDb(from));
    }

    /** 今日在线秒数：区间与 [dayStart, now] 的交集之和。 */
    public long onlineSecondsToday(String driverId, Instant dayStart, Instant now) {
        long total = 0L;
        for (Session session : findOverlapping(driverId, dayStart, now)) {
            Instant start = session.startedAt().isBefore(dayStart) ? dayStart : session.startedAt();
            Instant end = session.endedAt() == null || session.endedAt().isAfter(now) ? now : session.endedAt();
            if (end.isAfter(start)) {
                total += Times.secondsBetween(start, end);
            }
        }
        return total;
    }
}
