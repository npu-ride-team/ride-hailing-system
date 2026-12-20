package com.rh.map.infra.persistence;

import com.rh.common.time.Times;
import com.rh.map.domain.model.RouteRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** 路线缓存持久化。命中即 {@code hit_count + 1}，便于观察缓存效果。 */
@Repository
public class RouteCacheRepository {

    private static final RowMapper<RouteRecord> MAPPER = (rs, rowNum) -> new RouteRecord(
            rs.getString("route_id"),
            rs.getString("route_key"),
            rs.getDouble("origin_lng"),
            rs.getDouble("origin_lat"),
            rs.getDouble("dest_lng"),
            rs.getDouble("dest_lat"),
            rs.getString("strategy"),
            rs.getInt("distance_meters"),
            rs.getInt("duration_seconds"),
            rs.getString("polyline"),
            rs.getString("provider"),
            Times.fromDb(rs.getObject("expires_at", LocalDateTime.class)));

    private final JdbcTemplate jdbcTemplate;

    public RouteCacheRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<RouteRecord> findByKey(String routeKey) {
        List<RouteRecord> rows = jdbcTemplate.query(
                "SELECT * FROM t_route_cache WHERE route_key = ? AND expires_at > ?",
                MAPPER, routeKey, Times.toDb(Instant.now()));
        return rows.stream().findFirst();
    }

    public Optional<RouteRecord> findById(String routeId) {
        List<RouteRecord> rows = jdbcTemplate.query(
                "SELECT * FROM t_route_cache WHERE route_id = ? AND expires_at > ?",
                MAPPER, routeId, Times.toDb(Instant.now()));
        return rows.stream().findFirst();
    }

    /** 校验 Redis 命中的路线归属和计价依据，避免为此重新拉取长轨迹。 */
    public boolean matchesSnapshot(String key, String id, int distance, int duration) {
        return !jdbcTemplate.queryForList("""
                SELECT 1 FROM t_route_cache
                WHERE route_key=? AND route_id=? AND distance_meters=? AND duration_seconds=? AND expires_at>?
                """, key, id, distance, duration, Times.toDb(Instant.now())).isEmpty();
    }

    /**
     * 写入路线并累加命中数。{@code route_key} 唯一，因此并发下只会有一行；
     * 返回库中实际的 {@code route_id}，保证"同一路线同一个 routeId"。
     */
    @org.springframework.transaction.annotation.Transactional
    public String upsertAndGetId(RouteRecord record) {
        // 并发刷新时只允许第一笔替换过期行，旧 routeId 不能被用来引用新版里程。
        var now = Times.toDb(Instant.now());
        int replaced = jdbcTemplate.update("""
                UPDATE t_route_cache SET route_id=?,origin_lng=?,origin_lat=?,dest_lng=?,dest_lat=?,
                    strategy=?, distance_meters=?, duration_seconds=?, polyline=?, provider=?,
                    created_at=?, expires_at=?, hit_count=0
                WHERE route_key=? AND expires_at<=?
                """, record.routeId(),record.originLng(),record.originLat(),record.destLng(),record.destLat(),
                record.strategy(),record.distanceMeters(),record.durationSeconds(),record.polylineJson(),record.provider(),
                now,Times.toDb(record.expiresAt()),record.routeKey(),now);
        if (replaced > 0) return record.routeId();
        int touched = jdbcTemplate.update(
                "UPDATE t_route_cache SET hit_count = hit_count + 1 WHERE route_key = ?", record.routeKey());
        if (touched == 0) {
            try {
                jdbcTemplate.update("""
                                INSERT INTO t_route_cache
                                    (route_key, route_id, origin_lng, origin_lat, dest_lng, dest_lat, strategy,
                                     distance_meters, duration_seconds, polyline, provider, created_at, expires_at, hit_count)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
                                """,
                        record.routeKey(), record.routeId(),
                        record.originLng(), record.originLat(), record.destLng(), record.destLat(),
                        record.strategy(), record.distanceMeters(), record.durationSeconds(),
                        record.polylineJson(), record.provider(),
                        Times.toDb(Instant.now()), Times.toDb(record.expiresAt()));
            } catch (org.springframework.dao.DuplicateKeyException ignored) {
                // 并发写入同一路线：已有行即为正确结果
            }
        }

        return jdbcTemplate.queryForObject(
                "SELECT route_id FROM t_route_cache WHERE route_key = ?",
                String.class, record.routeKey());
    }

    public void touch(String routeId) {
        jdbcTemplate.update("UPDATE t_route_cache SET hit_count = hit_count + 1 WHERE route_id = ?", routeId);
    }
}
