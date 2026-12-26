package cn.npu.ride.integration;

import cn.npu.ride.ApiError;
import cn.npu.ride.OrderService;
import com.rh.common.error.BizException;
import com.rh.common.geo.GeoMath;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.event.DriverAvailable;
import com.rh.dispatch.domain.model.DriverWorkStatus;
import com.rh.dispatch.domain.model.WorkStatus;
import com.rh.dispatch.domain.port.DriverQualificationPort;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Map;


/** 司机先定位再出车、先出车再定位，都在提交后从现有待接订单中补派。 */
@Service
public class WaitingOrderMatcher {
    private static final Logger log = LoggerFactory.getLogger(WaitingOrderMatcher.class);
    private final TransactionTemplate tx;
    private final NamedParameterJdbcTemplate db;
    private final WorkStatusRepository work;
    private final DriverQualificationPort eligibility;
    private final DispatchTaskRepository tasks;
    private final DispatchProperties properties;
    private final OrderService orders;
    private final QuotedDispatchBridge bridge;

    public WaitingOrderMatcher(PlatformTransactionManager manager, NamedParameterJdbcTemplate db,
                               WorkStatusRepository work, DriverQualificationPort eligibility,
                               DispatchTaskRepository tasks, DispatchProperties properties, OrderService orders,
                               QuotedDispatchBridge bridge) {
        this.tx = new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.db = db;
        this.work = work;
        this.eligibility = eligibility;
        this.tasks = tasks;
        this.properties = properties;
        this.orders = orders;
        this.bridge = bridge;
    }

    private record Waiting(long id, double lng, double lat) {}

    // 先单独提交重试时间，避免“暂无司机”导致事务回滚、热点订单占满全部批次。
    @org.springframework.scheduling.annotation.Scheduled(fixedDelayString = "${rh.dispatch.recovery-scan-ms:5000}")
    public void recover() {
        long now = Instant.now().toEpochMilli();
        var due = db.queryForList("""
                SELECT r.order_id FROM t_dispatch_recovery r JOIN ride_orders o ON o.id=r.order_id
                JOIN fare_order_quotes b ON b.order_id=o.id
                WHERE r.retry_at<=:now AND r.until_ms>:now AND o.status='WAITING' AND o.driver_id IS NULL
                  AND o.origin_lng IS NOT NULL AND o.origin_lat IS NOT NULL
                  AND o.dest_lng IS NOT NULL AND o.dest_lat IS NOT NULL
                  AND NOT EXISTS (SELECT 1 FROM t_dispatch_task t
                                  WHERE t.order_id=CONCAT('',r.order_id) AND t.active_flag=1)
                ORDER BY r.retry_at LIMIT 40
                """, Map.of("now",now),Long.class);
        for (long id : due) {
            try {
                if (db.update("""
                        UPDATE t_dispatch_recovery SET retry_at=:next WHERE order_id=:id AND retry_at<=:now
                        """,Map.of("next",now+15000L,"id",id,"now",now))!=1) continue;
                tx.executeWithoutResult(status -> {
                    var current = orders.locked(id);
                    if ("WAITING".equals(current.get("status")) && current.get("driver_id")==null)
                        bridge.offer(current);
                });
            } catch (BizException | ApiError.Failure unavailable) {
                log.debug("当前尚未匹配到司机 orderId={}",id);
            } catch (RuntimeException ex) {
                log.warn("自动补派失败，下轮继续 orderId={}",id,ex);
            }
        }
    }

    @TransactionalEventListener
    public void available(DriverAvailable event) {
        try {
            tx.executeWithoutResult(status -> match(event.driverId()));
        } catch (BizException | ApiError.Failure changed) {
            // 并发接单、取消、收车均可能使候选失效；下一次位置更新会重查。
            log.debug("补派条件已变化 driver={}", event.driverId());
        }
    }

    private void match(String driver) {
        DriverWorkStatus state = work.find(driver).orElse(null);
        if (!idle(state) || state.lastLng() == null || state.lastLat() == null || state.lastFixAt() == null
                || state.lastFixAt().isBefore(Instant.now().minusSeconds(properties.getLocationMaxAgeSeconds()))
                || tasks.findPushedForDriver(driver).isPresent()) return;
        var qualification = eligibility.get(driver).orElse(null);
        if (qualification == null || !qualification.approved() || !qualification.hasVehicle()) return;

        // 仅补派真实乘客的坐标订单，排除有效任务、主动拒单和仍在冷却的司机。
        var candidates = db.query("""
                SELECT o.id,o.origin_lng,o.origin_lat FROM ride_orders o
                JOIN fare_order_quotes f ON f.order_id=o.id JOIN fare_quotes q ON q.id=f.quote_id
                JOIN fare_rules r ON r.id=q.rule_id JOIN fare_cities c ON c.code=r.city_code AND c.enabled=TRUE
                JOIN ride_users p ON p.id=o.passenger_id
                JOIN t_dispatch_recovery rec ON rec.order_id=o.id AND rec.until_ms>:now
                WHERE o.status='WAITING' AND o.driver_id IS NULL AND r.city_code IN (:cities)
                  AND r.vehicle_type IN (:vehicles) AND o.origin_lng IS NOT NULL AND o.origin_lat IS NOT NULL
                  AND o.dest_lng IS NOT NULL AND o.dest_lat IS NOT NULL
                  AND p.username NOT LIKE '@demo-p:%'
                  AND NOT EXISTS (
                      SELECT 1 FROM t_dispatch_task t WHERE t.order_id=CONCAT('',o.id)
                        AND t.active_flag=1)
                ORDER BY o.id
                """, Map.of("cities", state.operatingCityCodes(), "vehicles", qualification.serviceTypes(),
                        "now", Instant.now().toEpochMilli()),
                (rs, i) -> new Waiting(rs.getLong("id"),
                        rs.getDouble("origin_lng"), rs.getDouble("origin_lat")));
        int maxRadius = properties.radiusForRound(properties.getMaxRounds());
        for (var pickup : candidates) {
            if (GeoMath.distanceMetersRounded(state.lastLng(), state.lastLat(), pickup.lng(), pickup.lat()) > maxRadius)
                continue;
            // 与正常派单相同，先锁订单再锁司机。并发落选时复核先前的匹配结果。
            var order = orders.locked(pickup.id());
            if (!"WAITING".equals(order.get("status")) || order.get("driver_id") != null) continue;
            String id = Long.toString(pickup.id());
            if (tasks.findActiveByOrderId(id).isPresent() || tasks.triedDrivers(id).contains(driver)) continue;
            bridge.offer(order);
            return;
        }
    }

    private boolean idle(DriverWorkStatus state) {
        return state != null && state.workStatus() == WorkStatus.ONLINE && state.currentOrderId() == null
                && state.hasOperatingCity();
    }
}
