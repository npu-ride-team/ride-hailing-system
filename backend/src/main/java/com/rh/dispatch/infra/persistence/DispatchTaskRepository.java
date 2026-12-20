package com.rh.dispatch.infra.persistence;

import com.rh.common.time.Times;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.model.TaskStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** 派单任务持久化。状态迁移一律条件更新（{@code WHERE status = ? AND version = ?}）。 */
@Repository
public class DispatchTaskRepository {

    private final JdbcTemplate jdbcTemplate;

    private final DispatchProperties properties;

    public DispatchTaskRepository(JdbcTemplate jdbcTemplate, DispatchProperties properties) {
        this.properties = properties;
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 旧库里的内部占位乘客不能再触发新派单。 */
    public boolean isLegacyPlaceholder(String passengerId) {
        return !jdbcTemplate.queryForList("""
                SELECT id FROM ride_users WHERE id=? AND role='PASSENGER' AND username LIKE '@demo-p:%'
                """, passengerId).isEmpty();
    }

    private static final RowMapper<DispatchTask> MAPPER = (rs, rowNum) -> new DispatchTask(
            rs.getLong("id"),
            rs.getString("attempt_id"),
            rs.getString("order_id"),
            rs.getInt("round"),
            rs.getString("driver_id"),
            rs.getString("passenger_id"),
            rs.getString("city_code"),
            TaskStatus.valueOf(rs.getString("status")),
            rs.getDouble("pickup_lng"),
            rs.getDouble("pickup_lat"),
            rs.getString("pickup_address"),
            (Double) rs.getObject("dest_lng", Double.class),
            (Double) rs.getObject("dest_lat", Double.class),
            rs.getString("dest_address"),
            (Integer) rs.getObject("distance_meters", Integer.class),
            (Integer) rs.getObject("duration_seconds", Integer.class),
            (Long) rs.getObject("estimated_amount_fen", Long.class),
            Times.fromDb(rs.getObject("expires_at", LocalDateTime.class)),
            Times.fromDb(rs.getObject("pushed_at", LocalDateTime.class)),
            Times.fromDb(rs.getObject("responded_at", LocalDateTime.class)),
            rs.getString("reject_reason"),
            rs.getLong("version"),
            Times.fromDb(rs.getObject("created_at", LocalDateTime.class)));

    public Optional<DispatchTask> findByAttemptId(String attemptId) {
        List<DispatchTask> rows = jdbcTemplate.query(
                "SELECT * FROM t_dispatch_task WHERE attempt_id = ?", MAPPER, attemptId);
        return rows.stream().findFirst();
    }

    /** 创建、拒单及超时重派均先锁订单，和接单/取消使用相同锁序。 */
    public boolean lockWaitingOrder(String orderId, String passengerId) {
        return !jdbcTemplate.queryForList("""
                SELECT id FROM ride_orders
                WHERE id=? AND passenger_id=? AND status='WAITING' AND driver_id IS NULL FOR UPDATE
                """, orderId, passengerId).isEmpty();
    }

    public boolean windowExpired(String orderId) {
        return !jdbcTemplate.queryForList(
                "SELECT order_id FROM t_dispatch_recovery WHERE order_id=? AND until_ms<=?",
                orderId,Instant.now().toEpochMilli()).isEmpty();
    }

    public List<String> triedDrivers(String orderId) {
        return jdbcTemplate.queryForList(
                """
                SELECT DISTINCT driver_id FROM t_dispatch_task WHERE order_id=?
                AND (status='REJECTED' OR active_flag=1 OR (status='EXPIRED' AND responded_at>?))
                """, String.class, orderId, Times.toDb(Instant.now().minusSeconds(properties.getMissedCooldownSeconds())));
    }

    /** 每轮从原始报价读取车型，不能信任重新派单时客户端提交的车型。 */
    public String requiredVehicleType(String orderId) {
        return jdbcTemplate.queryForList("""
                SELECT r.vehicle_type FROM fare_order_quotes f
                JOIN fare_quotes q ON q.id=f.quote_id JOIN fare_rules r ON r.id=q.rule_id
                WHERE f.order_id=?
                """, String.class, orderId).stream().findFirst().orElse(null);
    }

    public boolean offeredTo(String orderId, String driverId) {
        return !jdbcTemplate.queryForList("""
                SELECT id FROM t_dispatch_task WHERE order_id=? AND driver_id=?
                  AND active_flag=1 AND status='PUSHED' AND expires_at>?
                """, orderId, driverId, Times.toDb(Instant.now())).isEmpty();
    }

    public Optional<DispatchTask> findActiveByOrderId(String orderId) {
        List<DispatchTask> rows = jdbcTemplate.query(
                "SELECT * FROM t_dispatch_task WHERE order_id = ? AND active_flag = 1 ORDER BY round DESC LIMIT 1",
                MAPPER, orderId);
        return rows.stream().findFirst();
    }

    /** 司机端当前待处理任务（只返回 PUSHED，避免已过期任务继续弹窗）。 */
    public Optional<DispatchTask> findPushedForDriver(String driverId) {
        List<DispatchTask> rows = jdbcTemplate.query("""
                SELECT * FROM t_dispatch_task
                WHERE driver_id = ? AND status = 'PUSHED' AND active_flag=1 AND expires_at > ?
                ORDER BY id DESC LIMIT 1
                """, MAPPER, driverId, Times.toDb(Instant.now()));
        return rows.stream().findFirst();
    }

    public List<DispatchTask> findExpired(Instant now, int limit) {
        return jdbcTemplate.query("""
                SELECT * FROM t_dispatch_task
                WHERE status = 'PUSHED' AND active_flag=1 AND expires_at <= ?
                ORDER BY expires_at LIMIT ?
                """, MAPPER, Times.toDb(now), limit);
    }

    public long insert(DispatchTask task) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        Instant now = Instant.now();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO t_dispatch_task
                        (attempt_id, order_id, round, driver_id, passenger_id, city_code, status, active_flag,
                         pickup_lng, pickup_lat, pickup_address, dest_lng, dest_lat, dest_address,
                         distance_meters, duration_seconds, estimated_amount_fen,
                         expires_at, pushed_at, version, trace_id, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            int i = 1;
            ps.setString(i++, task.attemptId());
            ps.setString(i++, task.orderId());
            ps.setInt(i++, task.round());
            ps.setString(i++, task.driverId());
            ps.setString(i++, task.passengerId());
            ps.setString(i++, task.cityCode());
            ps.setString(i++, task.status().name());
            ps.setDouble(i++, task.pickupLng());
            ps.setDouble(i++, task.pickupLat());
            ps.setString(i++, task.pickupAddress());
            setNullableDouble(ps, i++, task.destLng());
            setNullableDouble(ps, i++, task.destLat());
            ps.setString(i++, task.destAddress());
            setNullableInt(ps, i++, task.distanceMeters());
            setNullableInt(ps, i++, task.durationSeconds());
            setNullableLong(ps, i++, task.estimatedAmountFen());
            ps.setObject(i++, Times.toDb(task.expiresAt()));
            ps.setObject(i++, Times.toDb(task.pushedAt() == null ? now : task.pushedAt()));
            ps.setString(i++, com.rh.common.trace.TraceContext.traceId());
            ps.setObject(i++, Times.toDb(now));
            ps.setObject(i, Times.toDb(now));
            return ps;
        }, keyHolder);

        Number key = keyHolder.getKey();
        return key == null ? 0L : key.longValue();
    }

    private void setNullableDouble(PreparedStatement ps, int index, Double value) throws java.sql.SQLException {
        if (value == null) {
            ps.setNull(index, Types.DECIMAL);
        } else {
            ps.setDouble(index, value);
        }
    }

    private void setNullableInt(PreparedStatement ps, int index, Integer value) throws java.sql.SQLException {
        if (value == null) {
            ps.setNull(index, Types.INTEGER);
        } else {
            ps.setInt(index, value);
        }
    }

    private void setNullableLong(PreparedStatement ps, int index, Long value) throws java.sql.SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    public int transition(long id, TaskStatus from, TaskStatus to, long expectedVersion,
                          Instant respondedAt, String reason) {
        return jdbcTemplate.update("""
                        UPDATE t_dispatch_task
                        SET status = ?,
                            active_flag = CASE WHEN ? IN ('REJECTED','EXPIRED','CANCELLED') THEN NULL ELSE active_flag END,
                            responded_at = ?, reject_reason = ?, version = version + 1, updated_at = ?
                        WHERE id = ? AND status = ? AND version = ?
                        """,
                to.name(), to.name(), respondedAt == null ? null : Times.toDb(respondedAt), reason,
                Times.toDb(Instant.now()), id, from.name(), expectedVersion);
    }

    /** A 通知停派：把该订单的有效任务置为终态。 */
    public int closeActiveByOrderId(String orderId, TaskStatus to, String reason) {
        return jdbcTemplate.update("""
                        UPDATE t_dispatch_task
                        SET status = ?, active_flag = NULL, reject_reason = ?, responded_at = ?,
                            version = version + 1, updated_at = ?
                        WHERE order_id = ? AND active_flag = 1
                        """,
                to.name(), reason, Times.toDb(Instant.now()), Times.toDb(Instant.now()), orderId);
    }

    public List<DispatchTask> findActiveByDriver(String driverId) {
        return jdbcTemplate.query(
                "SELECT * FROM t_dispatch_task WHERE driver_id = ? AND active_flag = 1", MAPPER, driverId);
    }

    public long countByStatus(TaskStatus status) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_dispatch_task WHERE status = ?", Long.class, status.name());
        return count == null ? 0L : count;
    }
}
