package cn.npu.ride.integration;

import cn.npu.ride.ApiError;
import cn.npu.ride.AuthService;
import cn.npu.ride.DriverStep;
import cn.npu.ride.OrderService;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.dispatch.domain.port.AcceptResult;
import com.rh.dispatch.domain.port.OrderBrief;
import com.rh.dispatch.domain.port.OrderPort;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Timestamp;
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
    private final DispatchTaskRepository tasks;

    public LocalOrderPort(JdbcTemplate db, AuthService auth, OrderService orders,
                          DispatchTaskRepository tasks) {
        this.db = db;
        this.auth = auth;
        this.orders = orders;
        this.tasks = tasks;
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
        // 派单等内部调用不受用户历史范围限制。
        return findBrief(orderId, null);
    }

    Optional<OrderBrief> findForViewer(String orderId, boolean admin) {
        return findBrief(orderId, admin ? null : Timestamp.from(orders.historyStart()));
    }

    private Optional<OrderBrief> findBrief(String orderId, Timestamp cutoff) {
        Long id = parseId(orderId);
        if (id == null) {
            return Optional.empty();
        }
        String sql = "SELECT o.*, c.code AS city_code FROM ride_orders o LEFT JOIN fare_cities c ON c.name=o.city WHERE o.id=?";
        var rows = cutoff == null ? db.queryForList(sql, id) : db.queryForList(sql +
                " AND (o.created_at >= ? OR o.status NOT IN ('PAID','CANCELLED'))", id, cutoff);
        return rows.stream().findFirst().map(this::toBrief);
    }

    /** 待结算、待收款的订单全部保留。仅限制已支付的历史记录。 */
    List<OrderBrief> background(long driverId) {
        return db.queryForList("""
                SELECT o.*, c.code AS city_code FROM (
                    SELECT * FROM ride_orders
                    WHERE driver_id=? AND status IN ('FINISHED','PAYMENT_REQUESTED')
                    UNION ALL
                    SELECT * FROM (
                        SELECT * FROM ride_orders WHERE driver_id=? AND status='PAID' AND created_at>=?
                        ORDER BY updated_at DESC, id DESC LIMIT 30
                    ) recent_paid
                ) o LEFT JOIN fare_cities c ON c.name=o.city
                ORDER BY o.updated_at DESC, o.id DESC
                """, driverId, driverId, Timestamp.from(orders.historyStart())).stream()
                .map(this::toBrief).toList();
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
        if ("ACCEPT".equals(action)) {
            if (!tasks.offeredTo(orderId, actorId)) {
                throw new BizException(ErrorCode.RESOURCE_NOT_OWNED, "没有可接的派单任务，请刷新");
            }
        } else if (!actorId.equals(text(current.get("driver_id")))) {
            throw new BizException(ErrorCode.RESOURCE_NOT_OWNED, "只能操作本人承接的订单");
        }
        long version = number(current.get("version"), 0L);
        if (expectedVersion >= 0 && expectedVersion != version) {
            throw BizException.withData(ErrorCode.VERSION_CONFLICT, "订单已被更新，请刷新后重试",
                    conflictData(current));
        }

        AuthService.User driver = actorUser(actor);

        if ("CANCEL".equals(action)) {
            if (expectedVersion < 0) {
                throw BizException.ofField(ErrorCode.INVALID_PARAM, "expectedVersion", "请先刷新订单后再取消");
            }
            // 兼容司机接单后立即取消；出发后必须由带原因的取消接口提交。
            return cancel(driver, id, expectedVersion, "");
        }

        String internalAction;
        try {
            internalAction = "ACCEPT".equals(action) ? "accept" : DriverStep.valueOf(action).event;
        } catch (IllegalArgumentException ex) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "action", "不支持的动作 " + action);
        }

        try {
            Map<String, Object> updated = orders.action(driver, id, internalAction, version);
            if (action.equals("ARRIVE_DEST") && db.queryForObject(
                    "SELECT COUNT(*) FROM fare_order_quotes WHERE order_id=?", Integer.class, id) == 0) {
                // 仅历史无报价单保留自动收款。计价订单须确认实际行程后再结算。
                try {
                    updated = orders.action(driver, id, "request-payment");
                } catch (ApiError.Failure ex) {
                    log.info("到达终点后自动发起收款未成功 orderId={} reason={}", id, ex.getMessage());
                }
            }
            return toBrief(updated);
        } catch (ApiError.Failure failure) {
            if (failure.status() == 409) {
                var latest = db.queryForMap("SELECT status,version,driver_id FROM ride_orders WHERE id=?", id);
                if (number(latest.get("version"), 0L) != version) {
                    throw BizException.withData(ErrorCode.VERSION_CONFLICT, "订单已被更新，请刷新后重试",
                            conflictData(latest));
                }
            }
            throw translate(failure, current);
        }
    }

    public OrderBrief cancel(AuthService.User user, long id, long version, String reason) {
        return toBrief(orders.cancel(user, id, version, reason));
    }

    public void recordNoDriverAvailable(String orderId) {
        Long id = parseId(orderId);
        if (id != null) db.update("""
                INSERT INTO ride_events(order_id,actor_id,action)
                SELECT id,0,'NO_DRIVER_AVAILABLE' FROM ride_orders WHERE id=? AND status='WAITING'
                """,id);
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
                cityCodeOf(row),
                text(row.get("origin_name")),
                text(row.get("destination_name")),
                decimal(row.get("origin_lng")),
                decimal(row.get("origin_lat")),
                decimal(row.get("dest_lng")),
                decimal(row.get("dest_lat")),
                amount.movePointRight(2).longValue());
    }

    static int statusNumber(String status) {
        return statusOf(status).number();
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
    private String cityCodeOf(Map<String, Object> row) {
        String cityName = text(row.get("city"));
        // 列表查询已经关联城市。即使历史城市没有匹配，也不逐单发起额外查询。
        if (row.containsKey("city_code")) {
            String code = text(row.get("city_code"));
            return code == null ? cityName : code;
        }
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
