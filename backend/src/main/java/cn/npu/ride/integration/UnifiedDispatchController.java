package cn.npu.ride.integration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.dispatch.domain.port.OrderBrief;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import com.rh.web3.AuthContext;

import cn.npu.ride.AuthService;
import cn.npu.ride.OrderService;

/**
 * C 端页面与统一后端之间的兼容入口。
 *
 * <p>
 * 这些路径原本由 A 的独立订单服务和契约替身提供。统一后仍保持原 URL， 但实现直接落到 {@link LocalOrderPort} 与 {@link OrderService}，不再需要 contract-mock。
 * </p>
 */
@RestController
public class UnifiedDispatchController {

    private final LocalOrderPort orderPort;
    private final DispatchTaskRepository tasks;
    private final JdbcTemplate db;
    private final AuthService auth;
    private final cn.npu.ride.ServiceAreas areas;

    public UnifiedDispatchController(LocalOrderPort orderPort, JdbcTemplate db, AuthService auth,
        DispatchTaskRepository tasks, cn.npu.ride.ServiceAreas areas) {
        this.areas = areas;
        this.orderPort = orderPort;
        this.tasks = tasks;
        this.db = db;
        this.auth = auth;
    }

    public record OrderAction(String orderId, String action, Long expectedVersion) {
    }

    @GetMapping({"/api/order/current", "/api/order/current-order-detail"})
    public ApiResponse<OrderBrief> current(AuthContext authContext) {
        if ("PASSENGER".equals(authContext.role())) {
            var rows = db.queryForList("""
                SELECT * FROM ride_orders WHERE passenger_id=? AND status NOT IN ('CANCELLED','PAID')
                ORDER BY id DESC LIMIT 1
                """, Long.parseLong(authContext.userId()));
            return ApiResponse.ok(rows.isEmpty() ? null : orderPort.toBrief(rows.get(0)));
        }
        requireDriver(authContext);
        OrderBrief current = orderPort.currentForDriver(authContext.userId()).orElse(null);
        return ApiResponse.ok(current);
    }

    /**
     * 后台订单列表：司机名下已到达终点/待支付/已完成的单。 只有已支付的历史订单限量，避免新完成的订单把仍需结算的行程挤出工作台。
     */
    @GetMapping("/api/order/background")
    public ApiResponse<List<OrderBrief>> background(AuthContext authContext) {
        requireDriver(authContext);
        return ApiResponse.ok(orderPort.background(Long.parseLong(authContext.userId())));
    }

    @GetMapping("/api/order/{orderId}")
    public ApiResponse<OrderBrief> detail(AuthContext authContext, @PathVariable String orderId) {
        OrderBrief order = orderPort.findForViewer(orderId, authContext.isAdmin())
            .orElseThrow(() -> new BizException(ErrorCode.ORDER_NOT_FOUND));
        boolean unassignedForDispatch = order.status() == 1 && order.driverId() == null;
        if (!authContext.isAdmin() && !Objects.equals(order.driverId(), authContext.userId())
            && !Objects.equals(order.passengerId(), authContext.userId())
            && !(authContext.isDriver() && unassignedForDispatch && tasks.offeredTo(orderId, authContext.userId()))) {
            throw new BizException(ErrorCode.RESOURCE_NOT_OWNED);
        }
        return ApiResponse.ok(order);
    }

    @PutMapping("/api/order")
    public ApiResponse<OrderBrief> action(AuthContext authContext, @RequestBody OrderAction request) {
        requireDriver(authContext);
        if (request == null || request.orderId() == null || request.action() == null) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "orderId", "订单号与动作不能为空");
        }
        if (request.expectedVersion() != null && request.expectedVersion() < 0) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "expectedVersion", "订单版本不能为负数");
        }
        long expected = request.expectedVersion() == null ? -1L : request.expectedVersion();
        return ApiResponse.ok(
            orderPort.perform(request.orderId(), authContext.userId(), authContext.role(), request.action(), expected));
    }

    @GetMapping("/api/cities")
    public ApiResponse<List<Map<String, Object>>> cities() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (var area : areas.all()) {
            if (area.archived()) {
                continue;
            }
            var data = new LinkedHashMap<String, Object>();
            data.put("cityCode", area.code());
            data.put("name", area.name());
            data.put("opened", area.open());
            data.put("carTypes", area.carTypes());
            data.put("centerLng", area.lng());
            data.put("centerLat", area.lat());
            data.put("radiusMeters", area.radius());
            result.add(data);
        }
        return ApiResponse.ok(result);
    }

    /** 旧版无版本号的取消请求仅作用于首版待接单，防止误取消刚接走的订单。 */
    @PostMapping("/api/passenger/orders/{orderId}/cancel")
    public ApiResponse<OrderBrief> cancelPassengerOrder(AuthContext context, @PathVariable String orderId) {
        if (!context.isPassenger()) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        Long id = parseNumeric(orderId);
        if (id == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        return ApiResponse.ok(orderPort.cancel(auth.find(Long.parseLong(context.userId())), id, 1, ""));
    }

    private static Long parseNumeric(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private void requireDriver(AuthContext context) {
        if (!context.isDriver()) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅司机账号可访问该接口");
        }
    }

}
