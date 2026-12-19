package cn.npu.ride.integration;

import cn.npu.ride.ApiError;
import cn.npu.ride.AuthService;
import cn.npu.ride.OrderService;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.dispatch.domain.port.AcceptResult;
import com.rh.dispatch.domain.port.OrderBrief;
import com.rh.dispatch.domain.port.OrderPort;
import com.rh.dispatch.domain.service.DispatchEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 订单 Port 的单体实现。
 *
 * <p>以前 C 通过 HTTP 调 A 的 order-service；现在直接复用 {@link OrderService} 的原子状态迁移，
 * 因此不再有两本订单账。外部契约仍保留 1—9 状态码，只在边界做一次映射，
 * 其它模块不感知 A 内部的英文状态名。</p>
 */
@Component
public class LocalOrderPort implements OrderPort {

    private static final Logger log = LoggerFactory.getLogger(LocalOrderPort.class);

    private final JdbcTemplate db;
    private final AuthService auth;
    private final OrderService orders;
    private final ObjectProvider<DispatchEngine> dispatchEngine;

    public LocalOrderPort(JdbcTemplate db, AuthService auth, OrderService orders,
                          ObjectProvider<DispatchEngine> dispatchEngine) {
        this.db = db;
        this.auth = auth;
        this.orders = orders;
        this.dispatchEngine = dispatchEngine;
    }

    @Override
    public Optional<OrderBrief> findCurrentByDriver(String driverId) {
        Long id = parseId(driverId);
        if (id == null) {
            return Optional.empty();
        }
        // 只返回仍占用运力的单（接驾/行程中 2-5）。到达终点(6)/发起收款(7)挂后台，
        // 不再占据"当前订单"，司机可立即接下一单。
        List<Map<String, Object>> rows = db.queryForList("""
                SELECT * FROM ride_orders
                WHERE driver_id = ?
                  AND status IN ('ACCEPTED','PICKING_UP','ARRIVED','IN_PROGRESS')
                ORDER BY updated_at DESC, id DESC LIMIT 1
                """, id);
        return rows.stream().findFirst().map(this::toBrief);
    }

    @Override
    public Optional<OrderBrief> findById(String orderId) {
        Long id = parseId(orderId);
        if (id == null) {
            return Optional.empty();
        }
        List<Map<String, Object>> rows = db.queryForList("SELECT * FROM ride_orders WHERE id=?", id);
        return rows.stream().findFirst().map(this::toBrief);
    }

    @Override
    public void recordNoDriverAvailable(String orderId) {
        Long id = parseId(orderId);
        if (id == null) {
            return;
        }
        try {
            // 仅记事件供排查与后续补偿；IF-07 要求不要把订单置为失败终态。
            orders.recordSystemEvent(id, "NO_DRIVER_AVAILABLE");
            log.info("派单无可用司机已回写事件 orderId={}", orderId);
        } catch (RuntimeException ex) {
            log.warn("回写 NO_DRIVER_AVAILABLE 事件失败 orderId={} error={}", orderId, ex.getMessage());
        }
    }

    @Override
    public AcceptResult accept(String orderId, String driverId, long expectedVersion, String idempotencyKey) {
        try {
            OrderBrief result = perform(orderId, driverId, "DRIVER", "ACCEPT", expectedVersion);
            return new AcceptResult.Accepted(result.status(), result.version());
        } catch (BizException ex) {
            Map<String, Object> data = ex.data() == null ? Map.of() : ex.data();
            Integer currentStatus = data.get("currentStatus") instanceof Number n ? n.intValue() : null;
            Long currentVersion = data.get("currentVersion") instanceof Number n ? n.longValue() : null;
            return new AcceptResult.Conflict(ex.errorCode().code(), ex.getMessage(),
                    currentStatus, currentVersion, null);
        }
    }

    /** 司机端订单动作，供统一订单兼容控制器调用。 */
    public OrderBrief perform(String orderId, String actorId, String role, String action, long expectedVersion) {
        if (!"DRIVER".equals(role)) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅司机账号可执行行程动作");
        }
        Long id = parseId(orderId);
        Long actor = parseId(actorId);
        if (id == null || actor == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }

        Map<String, Object> current = db.queryForList(
                        "SELECT * FROM ride_orders WHERE id=?", id)
                .stream().findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.ORDER_NOT_FOUND));
        long version = number(current.get("version"), 0L);
        if (expectedVersion >= 0 && expectedVersion != version) {
            throw BizException.withData(ErrorCode.VERSION_CONFLICT, "订单已被更新，请刷新后重试",
                    conflictData(current));
        }

        AuthService.User driver = actorUser(actor);
        if (action.equals("ACCEPT")) {
            // C 侧在线状态是派单事实；A 的旧字段只作兼容校验，接单前同步，避免两处状态互相打架。
            db.update("UPDATE ride_users SET online=TRUE WHERE id=? AND role='DRIVER'", actor);
        }

        String internalAction = switch (action) {
            case "DEPART_PICKUP" -> "depart";
            case "ARRIVE_PICKUP" -> "arrive";
            case "BOARD" -> "start";
            case "ARRIVE_DEST" -> "finish";
            case "REQUEST_PAY" -> "request-payment";
            case "CANCEL" -> "cancel";
            case "ACCEPT" -> "accept";
            default -> throw BizException.ofField(ErrorCode.INVALID_PARAM, "action",
                    "不支持的动作 " + action);
        };

        try {
            Map<String, Object> updated = orders.action(driver, id, internalAction);
            if (action.equals("ACCEPT")) {
                callback(id, "ACCEPTED");
            } else if (action.equals("CANCEL")) {
                callback(id, "CANCELLED");
            } else if (action.equals("ARRIVE_DEST")) {
                // 释放点定在"到达终点"：自动发起收款，收款/支付挂后台，司机立即恢复可接单。
                // 计价单若账单尚未结算则保持状态6，收款入口可在后台继续，不阻塞司机释放。
                try {
                    updated = orders.action(driver, id, "request-payment");
                } catch (ApiError.Failure ex) {
                    log.info("到达终点后自动发起收款未成功 orderId={} reason={}", id, ex.getMessage());
                }
                callback(id, "COMPLETED");
            }
            return toBrief(updated);
        } catch (ApiError.Failure failure) {
            throw translate(failure, current);
        }
    }

    /** 兼容旧联调页：查询进行中的司机订单没有任务时返回 null，而不是 404。 */
    public Optional<OrderBrief> currentForDriver(String driverId) {
        return findCurrentByDriver(driverId);
    }

    private BizException translate(ApiError.Failure failure, Map<String, Object> current) {
        int status = failure.status();
        String message = failure.getMessage() == null ? "订单操作失败" : failure.getMessage();
        if (status == 403) {
            if (message.contains("接单") || message.contains("审核")) {
                return new BizException(ErrorCode.DRIVER_NOT_APPROVED, message);
            }
            return new BizException(ErrorCode.FORBIDDEN, message);
        }
        if (status == 409) {
            ErrorCode code = message.contains("已被接走") || message.contains("已被其他")
                    ? ErrorCode.ORDER_ALREADY_ACCEPTED
                    : message.contains("未完成订单") ? ErrorCode.ACTIVE_ORDER_EXISTS
                    : ErrorCode.ORDER_STATE_CONFLICT;
            return BizException.withData(code, message, conflictData(current));
        }
        if (status == 404) {
            return new BizException(ErrorCode.ORDER_NOT_FOUND, message);
        }
        return new BizException(ErrorCode.INVALID_PARAM, message);
    }

    private Map<String, Object> conflictData(Map<String, Object> order) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("currentStatus", statusOf(String.valueOf(order.getOrDefault("status", ""))).number());
        data.put("currentVersion", number(order.get("version"), 0L));
        if (order.get("driver_id") != null) {
            data.put("driverId", String.valueOf(order.get("driver_id")));
        }
        return data;
    }

    private AuthService.User actorUser(long id) {
        try {
            return auth.find(id);
        } catch (RuntimeException ex) {
            throw new BizException(ErrorCode.UNAUTHENTICATED, "登录用户不存在，请重新登录");
        }
    }

    private void callback(long orderId, String reason) {
        DispatchEngine engine = dispatchEngine.getIfAvailable();
        if (engine != null) {
            engine.handleOrderCallback(Long.toString(orderId), reason);
        }
    }

    public OrderBrief toBrief(Map<String, Object> row) {
        StatusInfo status = statusOf(String.valueOf(row.get("status") == null ? "" : row.get("status")));
        long orderId = number(row.get("id"), 0L);
        BigDecimal amount = row.get("amount") instanceof BigDecimal value ? value : BigDecimal.ZERO;
        return new OrderBrief(
                Long.toString(orderId),
                status.number(),
                status.code(),
                status.label(),
                number(row.get("version"), 0L),
                text(row.get("passenger_id")),
                text(row.get("driver_id")),
                cityCodeOf(text(row.get("city"))),
                text(row.get("origin_name")),
                text(row.get("destination_name")),
                decimal(row.get("origin_lng")),
                decimal(row.get("origin_lat")),
                decimal(row.get("dest_lng")),
                decimal(row.get("dest_lat")),
                amount.movePointRight(2).longValue());
    }

    private static StatusInfo statusOf(String status) {
        return switch (status) {
            case "WAITING" -> new StatusInfo(1, "CREATED", "待接单");
            case "ACCEPTED" -> new StatusInfo(2, "ACCEPTED", "司机接单");
            case "PICKING_UP" -> new StatusInfo(3, "PICKING_UP", "去接乘客");
            case "ARRIVED" -> new StatusInfo(4, "ARRIVED_PICKUP", "到达起点");
            case "IN_PROGRESS" -> new StatusInfo(5, "IN_TRIP", "行程中");
            case "FINISHED" -> new StatusInfo(6, "ARRIVED_DEST", "到达终点");
            case "PAYMENT_REQUESTED" -> new StatusInfo(7, "PAY_REQUESTED", "发起收款");
            case "PAID" -> new StatusInfo(8, "PAID", "支付完成");
            case "CANCELLED" -> new StatusInfo(9, "CANCELLED", "已取消");
            default -> new StatusInfo(0, "UNKNOWN", "未知");
        };
    }

    private record StatusInfo(int number, String code, String label) {
    }

    /** 订单表存中文城市名，对外契约使用城市编码；无法匹配时保留原名便于排障。 */
    private String cityCodeOf(String cityName) {
        if (cityName == null) {
            return null;
        }
        List<String> codes = db.queryForList(
                "SELECT code FROM fare_cities WHERE name=? LIMIT 1", String.class, cityName);
        return codes.isEmpty() ? cityName : codes.get(0);
    }

    private static Long parseId(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static long number(Object value, long fallback) {
        return value instanceof Number n ? n.longValue() : fallback;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static BigDecimal decimal(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof BigDecimal decimal ? decimal : new BigDecimal(String.valueOf(value));
    }
}
