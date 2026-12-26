package cn.npu.ride;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.model.TaskStatus;
import com.rh.dispatch.domain.model.WorkStatus;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import com.rh.dispatch.infra.persistence.OnlineDurationRepository;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;
import com.rh.dispatch.infra.redis.DriverGeoIndex;

/** 出车租约按司机聚合。退出、停用和超时均与接单按相同次序锁定司机账号。 */
@Service
public class DriverPresence {
    private static final Logger LOG = LoggerFactory.getLogger(DriverPresence.class);
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final WorkStatusRepository work;
    private final DispatchTaskRepository tasks;
    private final OnlineDurationRepository durations;
    private final DriverGeoIndex geo;
    private final DispatchProperties properties;

    public DriverPresence(JdbcTemplate db, PlatformTransactionManager manager, WorkStatusRepository work,
        DispatchTaskRepository tasks, OnlineDurationRepository durations, DriverGeoIndex geo,
        DispatchProperties properties) {
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        this.work = work;
        this.tasks = tasks;
        this.durations = durations;
        this.geo = geo;
        this.properties = properties;
    }

    /** 在持有司机状态锁时启动租约；已结束的租约不能被迟到的心跳再次打开。 */
    public void open(String driver) {
        db.update("DELETE FROM t_driver_heartbeat WHERE driver_id=?", driver);
        db.update("INSERT INTO t_driver_heartbeat(driver_id,seen_ms) VALUES(?,?)", driver,
            Instant.now().toEpochMilli());
    }

    public void heartbeat(String driver) {
        db.update("UPDATE t_driver_heartbeat SET seen_ms=? WHERE driver_id=?", Instant.now().toEpochMilli(), driver);
    }

    public void close(String driver) {
        db.update("DELETE FROM t_driver_heartbeat WHERE driver_id=?", driver);
        for (var task : tasks.findActiveByDriver(driver)) {
            if (task.status() == TaskStatus.PUSHED) {
                tasks.transition(task.id(), TaskStatus.PUSHED, TaskStatus.CANCELLED, task.version(), Instant.now(),
                    "OFFLINE");
            }
        }
    }

    @Transactional
    public void disconnect(long driverId) {
        disconnect(driverId, false);
    }

    private void disconnect(long id, boolean expiredOnly) {
        var accounts =
            db.queryForList("SELECT online FROM ride_users WHERE id=? AND role='DRIVER' FOR UPDATE", Boolean.class, id);
        if (accounts.isEmpty() || !accounts.get(0)) {
            return;
        }
        String driver = Long.toString(id);
        var current = work.lock(driver);
        Instant now = Instant.now();
        Instant end = now;
        if (expiredOnly) {
            var last = db.queryForList("SELECT seen_ms FROM t_driver_heartbeat WHERE driver_id=? FOR UPDATE",
                Long.class, driver);
            Instant seen =
                last.isEmpty() ? (current == null ? null : current.onlineSince()) : Instant.ofEpochMilli(last.get(0));
            if (seen != null) {
                end = seen.plusSeconds(properties.getHeartbeatTimeoutSeconds());
                if (end.isAfter(now)) {
                    return;
                }
                if (current != null && current.onlineSince() != null && end.isBefore(current.onlineSince())) {
                    end = current.onlineSince();
                }
            }
        }
        work.syncAccountOnline(driver, false);
        close(driver);
        durations.closeOpen(driver, end, expiredOnly ? "DISCONNECTED" : "SIGNED_OUT");
        if (current == null) {
            return;
        }
        // 在途保留 BUSY 与订单归属，允许恢复行程。送达/取消后自动转 OFFLINE。
        if (current.workStatus() == WorkStatus.ONLINE) {
            work.updateStatus(driver, WorkStatus.ONLINE, WorkStatus.OFFLINE, current.version(), null, null);
        }
        current.operatingCityCodes().forEach(city -> geo.remove(city, driver));
    }

    @Scheduled(fixedDelayString = "${rh.dispatch.presence-scan-ms:10000}",
        initialDelayString = "${rh.dispatch.presence-scan-ms:10000}")
    public void expire() {
        long cutoff = Instant.now().minusSeconds(properties.getHeartbeatTimeoutSeconds()).toEpochMilli();
        var stale = db.queryForList("""
            SELECT u.id FROM ride_users u JOIN t_driver_work_status w ON w.driver_id=CONCAT('',u.id)
            LEFT JOIN t_driver_heartbeat h ON h.driver_id=w.driver_id
            WHERE u.role='DRIVER' AND u.online=TRUE AND (h.seen_ms<=? OR h.seen_ms IS NULL)
            ORDER BY u.id LIMIT 100
            """, Long.class, cutoff);
        for (long id : stale) {
            try {
                tx.executeWithoutResult(state -> disconnect(id, true));
            } catch (RuntimeException ex) {
                LOG.warn("司机离线状态核对失败，下轮重试 driverId={}", id, ex);
            }
        }
    }
}
