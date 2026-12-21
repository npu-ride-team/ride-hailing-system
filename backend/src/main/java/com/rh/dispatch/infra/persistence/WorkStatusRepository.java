package com.rh.dispatch.infra.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.time.Times;
import com.rh.dispatch.domain.model.DriverWorkStatus;
import com.rh.dispatch.domain.model.LocationFix;
import com.rh.dispatch.domain.model.WorkStatus;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** 司机工作状态持久化。所有状态迁移都用 {@code WHERE version = ?} 做条件更新。 */
@Repository
public class WorkStatusRepository {

    // 旧库的工作状态快照没有精度列。复用位置序号索引复核最后一次采集，避免粗略点参与派单和到达判断。
    private static final String SELECT_STATUS = """
            SELECT w.*, (SELECT p.accuracy_m FROM t_driver_location p
                WHERE p.driver_id=w.driver_id ORDER BY p.seq DESC LIMIT 1) AS last_accuracy
            FROM t_driver_work_status w
            """;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public WorkStatusRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /** 单体内沿用旧接口的在线字段，先按用户加锁，与接单保持同一锁序。 */
    public void syncAccountOnline(String driverId, boolean online) {
        jdbcTemplate.update("UPDATE ride_users SET online=? WHERE id=? AND role='DRIVER'", online, driverId);
    }

    /** 司机出车与运营范围变更共用城市锁，按固定顺序逐个锁定，避免跨城互锁。 */
    public void lockCities(List<String> codes) {
        for (String code : codes.stream().filter(java.util.Objects::nonNull).distinct().sorted().toList()) {
            jdbcTemplate.queryForList("SELECT code FROM fare_cities WHERE code=? FOR UPDATE",code);
        }
    }

    public DriverWorkStatus lock(String driverId) {
        return jdbcTemplate.query(SELECT_STATUS + " WHERE driver_id=? FOR UPDATE",
                mapper(), driverId).stream().findFirst().orElse(null);
    }

    /** 选派允许跳过正在更新的候选；接单、位置上报等确定性业务操作仍使用 lock。 */
    public DriverWorkStatus tryLockForDispatch(String driverId) {
        return jdbcTemplate.query(SELECT_STATUS + " WHERE w.driver_id=? FOR UPDATE SKIP LOCKED",
                mapper(), driverId).stream().findFirst().orElse(null);
    }

    private RowMapper<DriverWorkStatus> mapper() {
        return (rs, rowNum) -> {
            boolean usable = LocationFix.usable(rs.getObject("last_accuracy", Integer.class));
            return new DriverWorkStatus(
                rs.getString("driver_id"),
                WorkStatus.valueOf(rs.getString("work_status")),
                Times.fromDb(rs.getObject("online_since", LocalDateTime.class)),
                rs.getString("current_order_id"),
                readCities(rs.getString("operating_city_codes")),
                usable ? rs.getObject("last_lng", Double.class) : null,
                usable ? rs.getObject("last_lat", Double.class) : null,
                usable ? Times.fromDb(rs.getObject("last_fix_at", LocalDateTime.class)) : null,
                rs.getLong("version"),
                Times.fromDb(rs.getObject("updated_at", LocalDateTime.class)));
        };
    }

    private List<String> readCities(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {
            });
        } catch (Exception ex) {
            return List.of();
        }
    }

    private String writeCities(List<String> cities) {
        if (cities == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(cities);
        } catch (Exception ex) {
            return "[]";
        }
    }

    /** 读取司机状态；不存在时返回空（不隐式创建，避免读请求产生写放大）。 */
    public Optional<DriverWorkStatus> find(String driverId) {
        List<DriverWorkStatus> rows = jdbcTemplate.query(
                SELECT_STATUS + " WHERE driver_id = ?", mapper(), driverId);
        return rows.stream().findFirst();
    }

    /** 首次访问时初始化一行 OFFLINE 记录。 */
    public void createIfAbsent(String driverId) {
        Instant now = Instant.now();
        try {
            jdbcTemplate.update("""
                            INSERT INTO t_driver_work_status
                                (driver_id, work_status, version, created_at, updated_at)
                            VALUES (?, 'OFFLINE', 0, ?, ?)
                            """,
                    driverId, Times.toDb(now), Times.toDb(now));
        } catch (DuplicateKeyException ignored) {
            // 并发初始化：已存在即可
        }
    }

    public Optional<DriverWorkStatus> findOrCreate(String driverId) {
        Optional<DriverWorkStatus> existing = find(driverId);
        if (existing.isPresent()) {
            return existing;
        }
        createIfAbsent(driverId);
        return find(driverId);
    }

    /**
     * 条件更新工作状态。
     *
     * @return 受影响行数；0 表示版本冲突或前置状态不匹配
     */
    public int updateStatus(String driverId, WorkStatus from, WorkStatus to, long expectedVersion,
                           Instant onlineSince, String currentOrderId) {
        // 收车时 online_since 必须显式置 NULL：用带类型的 null 参数，避免驱动推断类型失败
        Object onlineSinceParam = onlineSince == null
                ? new org.springframework.jdbc.core.SqlParameterValue(java.sql.Types.TIMESTAMP, null)
                : Times.toDb(onlineSince);

        return jdbcTemplate.update("""
                        UPDATE t_driver_work_status
                        SET work_status = ?, online_since = ?, current_order_id = ?,
                            version = version + 1, updated_at = ?
                        WHERE driver_id = ? AND version = ? AND work_status = ?
                        """,
                to.name(), onlineSinceParam, currentOrderId, Times.toDb(Instant.now()),
                driverId, expectedVersion, from.name());
    }

    /** 只占用在线空闲司机，不能把已收车司机重新上线。 */
    public int markBusy(String driverId, String orderId) {
        return jdbcTemplate.update("""
                        UPDATE t_driver_work_status
                        SET work_status = 'BUSY', current_order_id = ?, version = version + 1, updated_at = ?
                        WHERE driver_id = ? AND work_status = 'ONLINE' AND current_order_id IS NULL
                        """,
                orderId, Times.toDb(Instant.now()), driverId);
    }

    /**
     * 订单结束/取消后释放回 ONLINE。
     *
     * <p>精确匹配 {@code current_order_id = ?}：只有该司机确实正被这一单占用时才释放。
     * 重复回调时 current_order_id 已为 NULL，更新 0 行（幂等）；
     * 司机已接新单时 current_order_id 指向新单，旧单回调不会误清新单。</p>
     */
    public int releaseToOnline(String driverId, String orderId) {
        return jdbcTemplate.update("""
                        UPDATE t_driver_work_status
                        SET work_status = CASE WHEN EXISTS (
                            SELECT 1 FROM ride_users u WHERE u.id=? AND u.online=TRUE
                        ) THEN 'ONLINE' ELSE 'OFFLINE' END,
                            online_since = CASE WHEN EXISTS (
                                SELECT 1 FROM ride_users u WHERE u.id=? AND u.online=TRUE
                            ) THEN online_since ELSE NULL END,
                            current_order_id = NULL, version = version + 1, updated_at = ?
                        WHERE driver_id = ? AND current_order_id = ? AND work_status = 'BUSY'
                        """,
                driverId, driverId, Times.toDb(Instant.now()), driverId, orderId);
    }

    public int updateCities(String driverId, List<String> cities, long expectedVersion) {
        return jdbcTemplate.update("""
                        UPDATE t_driver_work_status
                        SET operating_city_codes = ?, version = version + 1, updated_at = ?
                        WHERE driver_id = ? AND version = ?
                        """,
                writeCities(cities), Times.toDb(Instant.now()), driverId, expectedVersion);
    }

    public void updateLastFix(String driverId, double lng, double lat, Instant at) {
        jdbcTemplate.update("""
                        UPDATE t_driver_work_status
                        SET last_lng = ?, last_lat = ?, last_fix_at = ?
                        WHERE driver_id = ?
                        """,
                lng, lat, Times.toDb(at), driverId);
    }

    // 先剔除正在处理另一笔邀请的司机，再取前 N 名，避免占满候选窗口并漏掉可接单者。
    private static final String NO_PENDING = """
             AND NOT EXISTS (SELECT 1 FROM t_dispatch_task t WHERE t.driver_id=w.driver_id
                 AND t.status='PUSHED' AND t.active_flag=1 AND t.expires_at > ?)
            """;

    /** 候选复核：按 ID 批量取，避免逐个查询。 */
    public List<DriverWorkStatus> findByDriverIds(Collection<String> driverIds) {
        if (driverIds == null || driverIds.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>(driverIds);
        args.add(Times.toDb(Instant.now()));
        String placeholders = String.join(",", driverIds.stream().map(id -> "?").toList());
        return jdbcTemplate.query(
                SELECT_STATUS + " WHERE driver_id IN (" + placeholders + ")" + NO_PENDING,
                mapper(), args.toArray());
    }

    public long countOnline() {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_driver_work_status WHERE work_status IN ('ONLINE','BUSY')", Long.class);
        return count == null ? 0L : count;
    }

    /**
     * 兜底候选查询：Redis GEO 不可用时（或已被清空）直接从 MySQL 找该城市的在线空闲司机。
     *
     * @param freshSince 只接受该时刻之后有定位的司机，避免把"位置早已过期"的人当候选
     */
    public List<DriverWorkStatus> findOnlineByCity(String cityCode, Instant freshSince) {
        return jdbcTemplate.query(SELECT_STATUS + """
                WHERE work_status = 'ONLINE'
                  AND current_order_id IS NULL
                  AND last_lng IS NOT NULL
                  AND last_fix_at >= ?
                  AND operating_city_codes LIKE ?
                """ + NO_PENDING, mapper(), Times.toDb(freshSince), "%\"" + cityCode + "\"%", Times.toDb(Instant.now()));
    }

}
