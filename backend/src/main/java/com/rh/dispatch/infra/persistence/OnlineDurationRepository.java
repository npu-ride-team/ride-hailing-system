package com.rh.dispatch.infra.persistence;

import com.rh.common.time.Times;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;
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

    /** 打开一个在线会话；已有未结束会话时忽略（并发由唯一索引 + 捕获重复键兜底）。 */
    public void open(String driverId, String sessionId, Instant startedAt) {
        try {
            jdbcTemplate.update("""
                            INSERT INTO t_driver_online_duration
                                (driver_id, session_id, started_at, created_at)
                            VALUES (?, ?, ?, ?)
                            """,
                    driverId, sessionId, Times.toDb(startedAt), Times.toDb(Instant.now()));
        } catch (org.springframework.dao.DuplicateKeyException ignored) {
            // 同一司机已有进行中的在线区间：不重复开新会话
        }
    }

    public void closeOpen(String driverId, Instant endedAt, String reason) {
        List<Instant> starts = jdbcTemplate.query(
                "SELECT started_at FROM t_driver_online_duration WHERE driver_id=? AND ended_at IS NULL",
                (rs, rowNum) -> Times.fromDb(rs.getObject("started_at", LocalDateTime.class)),
                driverId);
        jdbcTemplate.update("""
                        UPDATE t_driver_online_duration
                        SET ended_at = ?, duration_seconds = ?, close_reason = ?
                        WHERE driver_id = ? AND ended_at IS NULL
                        """,
                Times.toDb(endedAt),
                starts.isEmpty() ? 0L : Math.max(0L, Times.secondsBetween(starts.get(0), endedAt)),
                reason, driverId);
    }

    public String latestClosure(String driverId) {
        var reasons = jdbcTemplate.queryForList("""
                SELECT close_reason FROM t_driver_online_duration
                WHERE driver_id=? ORDER BY id DESC LIMIT 1
                """,String.class,driverId);
        return reasons.isEmpty() ? null : reasons.get(0);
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

    /** 区间按起始时间升序，重连产生的重叠区间只计一次。合并后再取整秒。 */
    public long onlineSecondsToday(String driverId, Instant dayStart, Instant now) {
        Duration total = Duration.ZERO;
        Instant countedUntil = dayStart;
        for (Session session : findOverlapping(driverId, dayStart, now)) {
            Instant start = session.startedAt().isBefore(countedUntil) ? countedUntil : session.startedAt();
            Instant end = session.endedAt() == null || session.endedAt().isAfter(now) ? now : session.endedAt();
            if (end.isAfter(start)) {
                total = total.plus(Duration.between(start, end));
                countedUntil = end;
            }
        }
        return total.getSeconds();
    }
}
