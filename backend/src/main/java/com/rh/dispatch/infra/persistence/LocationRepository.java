package com.rh.dispatch.infra.persistence;

import com.rh.common.time.Times;
import com.rh.dispatch.domain.model.LocationFix;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;

/**
 * 位置点持久化。
 *
 * <p>{@code (driver_id, seq)} 唯一：重复上传直接判为幂等成功，乱序由 Redis 的 lastSeq 先挡，
 * 数据库唯一约束作为最后一道防线。</p>
 */
@Repository
public class LocationRepository {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public LocationRepository(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    private static final RowMapper<LocationFix> MAPPER = (rs, rowNum) -> new LocationFix(
            rs.getString("driver_id"),
            rs.getString("order_id"),
            rs.getString("city_code"),
            rs.getDouble("lng"),
            rs.getDouble("lat"),
            (Integer) rs.getObject("accuracy_m", Integer.class),
            Times.fromDb(rs.getObject("collected_at", LocalDateTime.class)),
            rs.getLong("seq"));

    /** @return true 表示新增成功，false 表示同一 (driver, seq) 已存在（幂等） */
    public boolean insert(LocationFix fix) {
        try {
            // 与行程起止时间的toEpochMilli()一致，防止末点被数据库舍入到结算窗口之外。
            Instant receivedAt = Instant.ofEpochMilli(clock.millis());
            jdbcTemplate.update("""
                            INSERT INTO t_driver_location
                                (driver_id, seq, order_id, city_code, lng, lat, accuracy_m, collected_at, received_at, trace_id)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """,
                    fix.driverId(), fix.seq(), fix.orderId(), fix.cityCode(),
                    fix.lng(), fix.lat(), fix.accuracyM(),
                    Times.toDb(fix.collectedAt()), Times.toDb(receivedAt),
                    com.rh.common.trace.TraceContext.traceId());
            return true;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    /** 总数与轨迹使用同一查询快照，避免查询过程中追加的新点改变抽样边界。 */
    public void visitOrder(String orderId, BiConsumer<LocationFix, Integer> visitor) {
        jdbcTemplate.query("""
                SELECT driver_id,order_id,city_code,lng,lat,accuracy_m,collected_at,seq,
                       COUNT(*) OVER () AS point_count FROM t_driver_location
                WHERE order_id = ? AND (accuracy_m IS NULL OR accuracy_m BETWEEN 0 AND ?)
                ORDER BY seq ASC
                """, rs -> {
            visitor.accept(MAPPER.mapRow(rs, 0), rs.getInt("point_count"));
        }, orderId, LocationFix.MAX_ACCURACY_METERS);
    }

    public Optional<LocationFix> findLastByOrder(String orderId) {
        List<LocationFix> rows = jdbcTemplate.query("""
                SELECT * FROM t_driver_location
                WHERE order_id = ? AND (accuracy_m IS NULL OR accuracy_m BETWEEN 0 AND ?)
                ORDER BY seq DESC LIMIT 1
                """, MAPPER, orderId, LocationFix.MAX_ACCURACY_METERS);
        return rows.stream().findFirst();
    }

    public Optional<LocationFix> findLastByDriver(String driverId) {
        List<LocationFix> rows = jdbcTemplate.query("""
                SELECT * FROM t_driver_location
                WHERE driver_id = ?
                ORDER BY seq DESC LIMIT 1
                """, MAPPER, driverId);
        return rows.stream().findFirst();
    }

    public int purgeOlderThan(Instant cutoff) {
        return jdbcTemplate.update("DELETE FROM t_driver_location WHERE collected_at < ?", Times.toDb(cutoff));
    }
}
