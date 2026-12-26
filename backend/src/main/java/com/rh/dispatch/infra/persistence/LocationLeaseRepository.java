package com.rh.dispatch.infra.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Clock;
import java.util.Objects;

/** 与轨迹共用司机行锁和事务，避免同一司机的设备、模拟窗口交替写入。 */
@Repository
public class LocationLeaseRepository {
    private static final long LEASE_MS = 35_000;
    private final JdbcTemplate db;
    private final Clock clock;

    public LocationLeaseRepository(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    public record Reporter(String session, String window, String source) {}

    // scope 取自已锁定的工作状态。空闲与每个行程独立，换单无需等待旧租期。
    public boolean occupied(String driverId, String orderId, Reporter reporter) {
        var owners = db.query("""
                SELECT session_ref, reporter_id, location_source FROM t_driver_location_lease
                WHERE driver_id = ? AND order_scope = ? AND expires_ms > ?
                """, (rs, row) -> new Reporter(rs.getString(1), rs.getString(2), rs.getString(3)),
                driverId, Objects.toString(orderId, ""), clock.millis());
        return !owners.isEmpty() && !owners.get(0).equals(reporter);
    }

    public void renew(String driverId, String orderId, Reporter reporter) {
        String scope = Objects.toString(orderId, "");
        long expires = clock.millis() + LEASE_MS;
        db.update("""
                INSERT INTO t_driver_location_lease
                    (driver_id, order_scope, session_ref, reporter_id, location_source, expires_ms)
                VALUES (?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE order_scope=?, session_ref=?, reporter_id=?, location_source=?, expires_ms=?
                """, driverId, scope, reporter.session(), reporter.window(), reporter.source(), expires,
                scope, reporter.session(), reporter.window(), reporter.source(), expires);
    }
}
