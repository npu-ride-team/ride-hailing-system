package cn.npu.ride.integration;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.geo.GeoMath;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.event.OutboxService;
import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.model.WorkStatus;
import com.rh.dispatch.domain.service.DispatchEngine;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;

/** IF-06/07/09：报价单创建提交后再尝试派单，动作回调则与订单状态同事务。 */
@Component
public class QuotedDispatchBridge {
    private static final Logger LOG = LoggerFactory.getLogger(QuotedDispatchBridge.class);
    private final JdbcTemplate db;
    private final ObjectProvider<DispatchEngine> engine;
    private final WorkStatusRepository work;
    private final DispatchProperties properties;
    private final DispatchTaskRepository tasks;
    private final OutboxService outbox;

    public QuotedDispatchBridge(JdbcTemplate db, ObjectProvider<DispatchEngine> engine, WorkStatusRepository work,
        DispatchProperties properties, DispatchTaskRepository tasks, OutboxService outbox) {
        this.db = db;
        this.engine = engine;
        this.work = work;
        this.properties = properties;
        this.tasks = tasks;
        this.outbox = outbox;
    }

    /** 既为司机上线即时补派设置截止时间，也记录进程中断后需要补偿的原单。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void schedule(long id) {
        long now = Instant.now().toEpochMilli();
        long until = now + properties.getMatchingWindowSeconds() * 1000L;
        if (db.update("UPDATE t_dispatch_recovery SET retry_at=?,until_ms=? WHERE order_id=?", now + 15000, until,
            id) == 0) {
            db.update("INSERT INTO t_dispatch_recovery(order_id,retry_at,until_ms) VALUES(?,?,?)", id, now + 15000,
                until);
        }
    }

    public Map<String, Object> dispatch(Map<String, Object> created) {
        var result = new LinkedHashMap<>(created);
        String state;
        if ("WAITING".equals(created.get("status"))) {
            db.update("UPDATE t_dispatch_recovery SET until_ms=? WHERE order_id=?",
                Instant.now().plusSeconds(properties.getMatchingWindowSeconds()).toEpochMilli(), created.get("id"));
        }
        try {
            state = dispatchState(created);
        } catch (BizException ex) {
            state = ex.errorCode() == ErrorCode.NO_DRIVER_AVAILABLE ? "NO_DRIVER" : "UNAVAILABLE";
        } catch (RuntimeException ex) {
            LOG.warn("订单已建，派单暂不可用 orderId={}", created.get("id"), ex);
            state = "UNAVAILABLE";
        }
        result.put("dispatchStatus", state);
        if ("NO_DRIVER".equals(state)) {
            result.put("dispatchMessage", "暂无可用司机，系统会尝试补派，您也可以稍后重试或取消订单。");
        }
        return result;
    }

    private String dispatchState(Map<String, Object> order) {
        if (!"WAITING".equals(order.get("status"))) {
            return "CLOSED";
        }
        if (order.get("origin_lng") == null || order.get("origin_lat") == null || order.get("dest_lng") == null
            || order.get("dest_lat") == null) {
            return "NO_LOCATION";
        }

        var result = offer(order);
        return result.task().expiresAt().isAfter(Instant.now()) ? "PUSHED" : "EXPIRED";
    }

    DispatchEngine.CreateResult offer(Map<String, Object> order) {
        return engine.getObject().createTask(command(order));
    }

    public void claim(Map<String, Object> order, String driver) {
        engine.getObject().claim(command(order), driver);
    }

    private DispatchEngine.CreateCommand command(Map<String, Object> order) {
        // 只使用已提交的订单、原始报价和快照金额，重试时不能改写位置或金额。
        var quote = db.queryForMap("""
            SELECT r.city_code, q.duration_minutes FROM fare_order_quotes b
            JOIN fare_quotes q ON q.id=b.quote_id JOIN fare_rules r ON q.rule_id=r.id
            WHERE b.order_id=?
            """, order.get("id"));
        int seconds = ((BigDecimal)quote.get("duration_minutes")).multiply(BigDecimal.valueOf(60))
            .setScale(0, RoundingMode.HALF_UP).intValueExact();
        return new DispatchEngine.CreateCommand(order.get("id").toString(), ((Number)order.get("version")).longValue(),
            (String)quote.get("city_code"), order.get("passenger_id").toString(), coordinate(order, "origin_lng"),
            coordinate(order, "origin_lat"), (String)order.get("origin_name"), coordinate(order, "dest_lng"),
            coordinate(order, "dest_lat"), (String)order.get("destination_name"),
            ((BigDecimal)order.get("distance_km")).movePointRight(3).intValueExact(), seconds,
            ((BigDecimal)order.get("amount")).movePointRight(2).longValueExact(), null);
    }

    private static double coordinate(Map<String, Object> order, String field) {
        return ((Number)order.get(field)).doubleValue();
    }

    /** 仅由订单状态更新成功的分支调用。订单、任务、司机状态和推送一起提交。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void callback(Map<String, Object> order, String action) {
        if ("request-payment".equals(action)) {
            return;
        } // PaymentUpdates 已发布 PAY_REQUEST。
        String id = order.get("id").toString();
        String driver = order.get("driver_id") == null ? null : order.get("driver_id").toString();
        // 未接单时司机只记录在有效任务中，须在关闭任务前取到接收者。
        if ("cancel".equals(action) && driver == null) {
            driver = tasks.findActiveByOrderId(id).map(DispatchTask::driverId).orElse(null);
        }
        String reason = switch (action) {
            case "accept" -> "ACCEPTED";
            case "cancel" -> "CANCELLED";
            case "finish" -> "COMPLETED";
            default -> null;
        };
        if (reason != null) {
            db.update("DELETE FROM t_dispatch_recovery WHERE order_id=?", order.get("id"));
            if (order.get("origin_lng") != null) {
                engine.getObject().handleOrderCallback(id, reason);
            } else if (driver != null) {
                if ("accept".equals(action)) {
                    work.markBusy(driver, id);
                } else {
                    work.releaseToOnline(driver, id);
                }
            }
        }

        var targets = new ArrayList<Map<String, String>>();
        targets.add(Map.of("userId", order.get("passenger_id").toString(), "role", "PASSENGER"));
        if (driver != null) {
            targets.add(Map.of("userId", driver, "role", "DRIVER"));
        }
        long version = ((Number)order.get("version")).longValue();
        int status = LocalOrderPort.statusNumber(order.get("status").toString());
        outbox.recordPush("ORDER_STATUS", id, version, targets,
            Map.of("orderId", id, "status", status, "version", version));
    }

    public void validateLocation(Map<String, Object> order, String action) {
        if (!"arrive".equals(action) && !"start".equals(action) && !"finish".equals(action)) {
            return;
        }
        if (order.get("origin_lng") == null || order.get("driver_id") == null) {
            return;
        }
        if (db.queryForObject("SELECT COUNT(*) FROM fare_order_quotes WHERE order_id=?", Integer.class,
            order.get("id")) == 0) {
            return;
        } // 历史无报价单仍走兼容流程
          // 与并发上报共用工作行锁，防止校验后被另一位置覆盖。锁序与取消、结单一致。
        var status = work.lock(order.get("driver_id").toString());
        if (status == null || status.workStatus() != WorkStatus.BUSY
            || !order.get("id").toString().equals(status.currentOrderId()) || status.lastLng() == null
            || status.lastLat() == null || status.lastFixAt() == null
            || status.lastFixAt().isBefore(Instant.now().minusSeconds(properties.getLocationMaxAgeSeconds()))) {
            throw new BizException(ErrorCode.DRIVER_TOO_FAR, "缺少有效的司机位置，请定位后重试");
        }
        boolean start = !"finish".equals(action);
        String prefix = start ? "origin_" : "dest_";
        int meters = GeoMath.distanceMetersRounded(status.lastLng(), status.lastLat(),
            coordinate(order, prefix + "lng"), coordinate(order, prefix + "lat"));
        if (meters > properties.getArrivalRadiusMeters()) {
            String target = start ? "上车点" : "目的地";
            throw new BizException(ErrorCode.DRIVER_TOO_FAR,
                "距离" + target + "还有 " + meters + " 米，请进入 " + properties.getArrivalRadiusMeters() + " 米范围后再确认");
        }
    }
}
