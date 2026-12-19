package cn.npu.ride.integration;

import cn.npu.ride.AuthService;
import cn.npu.ride.OrderService;
import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.geo.GeoMath;
import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.port.OrderBrief;
import com.rh.dispatch.domain.service.DispatchEngine;
import com.rh.web3.AuthContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * C 端页面与统一后端之间的兼容入口。
 *
 * <p>这些路径原本由 A 的独立订单服务和契约替身提供。统一后仍保持原 URL，
 * 但实现直接落到 {@link LocalOrderPort} 与 {@link OrderService}，不再需要 contract-mock。</p>
 */
@RestController
public class UnifiedDispatchController {

    private final LocalOrderPort orderPort;
    private final DispatchEngine dispatchEngine;
    private final JdbcTemplate db;
    private final AuthService auth;
    private final OrderService orders;
    private final boolean demoEnabled;

    public UnifiedDispatchController(LocalOrderPort orderPort, DispatchEngine dispatchEngine,
                                     JdbcTemplate db, AuthService auth, OrderService orders,
                                     @Value("${rh.integration.demo-enabled:true}") boolean demoEnabled) {
        this.orderPort = orderPort;
        this.dispatchEngine = dispatchEngine;
        this.db = db;
        this.auth = auth;
        this.orders = orders;
        this.demoEnabled = demoEnabled;
    }

    public record OrderAction(String orderId, String action, Long expectedVersion) {
    }

    public record DevOrder(String cityCode, Double originLng, Double originLat,
                           String originAddress, String destAddress) {
    }

    /** 乘客端下单请求（含路线坐标与距离；统一后端里 A 建单 + C 启动派单的衔接入口）。 */
    public record PassengerOrder(String cityCode, Double originLng, Double originLat, String originAddress,
                                 Double destLng, Double destLat, String destAddress,
                                 Integer distanceMeters, Integer durationSeconds) {
    }

    @GetMapping({"/api/order/current","/api/order/current-order-detail"})
    public ApiResponse<OrderBrief> current(AuthContext authContext) {
        if (authContext.isPassenger()) {
            var rows = db.queryForList("""
                    SELECT * FROM ride_orders WHERE passenger_id=?
                    AND status NOT IN ('PAID','CANCELLED') ORDER BY id DESC LIMIT 1
                    """, authContext.userId());
            return ApiResponse.ok(rows.stream().findFirst().map(orderPort::toBrief).orElse(null));
        }
        requireDriver(authContext);
        OrderBrief current = orderPort.currentForDriver(authContext.userId()).orElse(null);
        return ApiResponse.ok(current);
    }

    /**
     * 后台订单列表：司机名下已到达终点/待支付/已完成的单。
     * 这些单不再占用运力（不进 /api/order/current），仅用于工作台角标与支付结果查看。
     */
    @GetMapping("/api/order/background")
    public ApiResponse<List<OrderBrief>> background(AuthContext authContext) {
        requireDriver(authContext);
        List<OrderBrief> orders = db.queryForList("""
                        SELECT * FROM ride_orders
                        WHERE driver_id = ? AND status IN ('FINISHED','PAYMENT_REQUESTED','PAID')
                        ORDER BY updated_at DESC, id DESC LIMIT 30
                        """, authContext.userId()).stream()
                .map(orderPort::toBrief)
                .toList();
        return ApiResponse.ok(orders);
    }

    @GetMapping("/api/order/{orderId}")
    public ApiResponse<OrderBrief> detail(AuthContext authContext, @PathVariable String orderId) {
        OrderBrief order = orderPort.findById(orderId)
                .orElseThrow(() -> new BizException(ErrorCode.ORDER_NOT_FOUND));
        boolean unassignedForDispatch = authContext.isDriver() && order.status() == 1
                && orderPort.offered(orderId, authContext.userId());
        if (!authContext.isAdmin()
                && !Objects.equals(order.driverId(), authContext.userId())
                && !Objects.equals(order.passengerId(), authContext.userId())
                && !(authContext.isDriver() && unassignedForDispatch)) {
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
        if (request.expectedVersion() == null || request.expectedVersion() < 0) {
            throw new BizException(ErrorCode.INVALID_PARAM, "请提供订单版本");
        }
        long expected = request.expectedVersion();
        return ApiResponse.ok(orderPort.perform(request.orderId(), authContext.userId(),
                authContext.role(), request.action(), expected));
    }

    /** 司机端开城列表。保留 C 前端既有字段，并附带城市中心供定位降级使用。 */
    @GetMapping("/api/cities")
    public ApiResponse<List<Map<String, Object>>> cities() {
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT code, name, enabled FROM fare_cities ORDER BY enabled DESC, code");
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String code = String.valueOf(row.get("code"));
            Map<String, Object> city = new LinkedHashMap<>();
            city.put("cityCode", code);
            city.put("name", row.get("name"));
            city.put("opened", Boolean.TRUE.equals(row.get("enabled")));
            city.put("carTypes", List.of("ECONOMY", "PREMIUM"));
            double[] center = centerOf(code, String.valueOf(row.get("name")));
            if (center != null) {
                city.put("centerLng", center[0]);
                city.put("centerLat", center[1]);
            }
            result.add(city);
        }
        return ApiResponse.ok(result);
    }

    /** 开发演示：把当前登录司机标记为审核通过。 */
    @PostMapping("/api/integration/demo-driver")
    public ApiResponse<Map<String, Object>> prepareDriver(AuthContext authContext) {
        if (!demoEnabled) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        if (!authContext.isDriver()) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅司机账号可使用演示入口");
        }
        db.update("UPDATE ride_users SET approved=TRUE WHERE id=? AND role='DRIVER'",
                Long.parseLong(authContext.userId()));
        return ApiResponse.ok(Map.of("driverId", authContext.userId(), "approved", true));
    }

    /**
     * 开发演示造单：保留原 {@code /__mock__/order} 路径，内部改为真实订单 + 真实派单引擎。
     * 这是唯一保留的 mock 路径，且受 {@code rh.integration.demo-enabled} 控制。
     */
    @PostMapping("/__mock__/order")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createDemoOrder(
            AuthContext authContext,
            @RequestBody(required = false) DevOrder request) {
        if (!demoEnabled) {
            throw new BizException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        if (!authContext.isDriver()) {
            throw new BizException(ErrorCode.FORBIDDEN, "演示造单需使用司机账号");
        }
        long driverId = Long.parseLong(authContext.userId());

        String cityCode = trim(request == null ? null : request.cityCode());
        if (cityCode == null) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "cityCode", "请先设置运营城市");
        }
        List<Map<String, Object>> cities = db.queryForList(
                "SELECT name FROM fare_cities WHERE code=? AND enabled=TRUE", cityCode);
        if (cities.isEmpty()) {
            throw new BizException(ErrorCode.CITY_NOT_OPEN, "运营城市未开通：" + cityCode);
        }
        String cityName = String.valueOf(cities.get(0).get("name"));

        double originLng = value(request == null ? null : request.originLng(), 108.940174);
        double originLat = value(request == null ? null : request.originLat(), 34.341568);
        double destLng = originLng + 0.0087;
        double destLat = originLat + 0.0095;
        int distanceMeters = haversine(originLng, originLat, destLng, destLat);
        int durationSeconds = Math.max(300, Math.round(distanceMeters / 4.2f));
        BigDecimal distanceKm = BigDecimal.valueOf(distanceMeters)
                .divide(BigDecimal.valueOf(1000), 2, RoundingMode.HALF_UP);

        AuthService.User passenger = demoPassenger(driverId);
        String originAddress = request == null || request.originAddress() == null
                ? "司机当前位置附近" : request.originAddress();
        String destAddress = request == null || request.destAddress() == null
                ? "模拟目的地" : request.destAddress();

        Map<String, Object> created = orders.create(passenger, cityName, originAddress, destAddress, distanceKm);
        long orderId = ((Number) created.get("id")).longValue();
        db.update("""
                UPDATE ride_orders
                SET origin_lng=?, origin_lat=?, dest_lng=?, dest_lat=?, version=1
                WHERE id=?
                """, originLng, originLat, destLng, destLat, orderId);

        Map<String, Object> order = new LinkedHashMap<>();
        order.put("orderId", Long.toString(orderId));
        order.put("status", 1);
        order.put("version", 1);
        order.put("passengerId", Long.toString(passenger.id()));
        order.put("driverId", null);
        order.put("cityCode", cityCode);
        order.put("originAddress", originAddress);
        order.put("destAddress", destAddress);
        order.put("originLng", originLng);
        order.put("originLat", originLat);
        order.put("destLng", destLng);
        order.put("destLat", destLat);
        order.put("distanceMeters", distanceMeters);
        order.put("durationSeconds", durationSeconds);
        BigDecimal amount = created.get("amount") instanceof BigDecimal b ? b : BigDecimal.ZERO;
        order.put("estimatedAmountFen", amount.movePointRight(2).longValue());

        Map<String, Object> dispatch = new LinkedHashMap<>();
        try {
            DispatchEngine.CreateResult result = dispatchEngine.createTask(new DispatchEngine.CreateCommand(
                    Long.toString(orderId), 1L, cityCode, Long.toString(passenger.id()),
                    originLng, originLat, originAddress, destLng, destLat, destAddress,
                    distanceMeters, durationSeconds, amount.movePointRight(2).longValue(), 30,
                    Long.toString(driverId)));
            DispatchTask task = result.task();
            dispatch.put("attempted", true);
            dispatch.put("status", 200);
            dispatch.put("body", ApiResponse.ok(Map.of(
                    "attemptId", task.attemptId(),
                    "driverId", task.driverId(),
                    "candidateCount", result.candidateCount(),
                    "replayed", result.replayed())));
        } catch (BizException ex) {
            dispatch.put("attempted", true);
            dispatch.put("status", ex.errorCode().httpStatus());
            dispatch.put("body", ApiResponse.fail(ex.errorCode(), ex.getMessage(), ex.data(), ex.details()));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("order", order);
        data.put("dispatch", dispatch);
        return ResponseEntity.ok(ApiResponse.ok(data));
    }

    /**
     * 乘客端下单并启动真实派单（A 建单、C 派单的统一后端衔接）。
     *
     * <p>派单失败（如当前城市暂无可用司机）不阻断下单：订单保持待接单，按 IF-07 不置失败终态。</p>
     */
    @PostMapping("/api/passenger/orders")
    public ApiResponse<Map<String, Object>> createPassengerOrder(
            AuthContext authContext,
            @RequestBody(required = false) PassengerOrder request) {
        if (!authContext.isPassenger()) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅乘客账号可下单");
        }
        if (request == null || request.originLng() == null || request.originLat() == null
                || request.destLng() == null || request.destLat() == null) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "originLng", "起终点坐标不能为空");
        }
        if (!GeoMath.isValidLngLat(request.originLng(), request.originLat())
                || !GeoMath.isValidLngLat(request.destLng(), request.destLat())) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "originLng", "起终点坐标不合法");
        }
        String cityCode = trim(request.cityCode());
        if (cityCode == null) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "cityCode", "请选择运营城市");
        }
        List<Map<String, Object>> cities = db.queryForList(
                "SELECT name FROM fare_cities WHERE code=? AND enabled=TRUE", cityCode);
        if (cities.isEmpty()) {
            throw new BizException(ErrorCode.CITY_NOT_OPEN, "运营城市未开通：" + cityCode);
        }
        String cityName = String.valueOf(cities.get(0).get("name"));

        double originLng = request.originLng();
        double originLat = request.originLat();
        double destLng = request.destLng();
        double destLat = request.destLat();
        int distanceMeters = request.distanceMeters() != null && request.distanceMeters() > 0
                ? request.distanceMeters()
                : haversine(originLng, originLat, destLng, destLat);
        if (distanceMeters < 100 || distanceMeters > 200_000) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "distanceMeters", "行程距离需在 0.1 至 200 公里之间");
        }
        int durationSeconds = request.durationSeconds() != null && request.durationSeconds() > 0
                ? request.durationSeconds()
                : Math.max(60, Math.round(distanceMeters / 4.2f));
        BigDecimal distanceKm = BigDecimal.valueOf(distanceMeters)
                .divide(BigDecimal.valueOf(1000), 2, RoundingMode.HALF_UP);

        String originAddress = trim(request.originAddress());
        if (originAddress == null) {
            originAddress = "乘客上车点";
        }
        String destAddress = trim(request.destAddress());
        if (destAddress == null) {
            destAddress = "乘客目的地";
        }

        AuthService.User passenger = auth.find(Long.parseLong(authContext.userId()));
        Map<String, Object> created = orders.create(passenger, cityName, originAddress, destAddress, distanceKm);
        long orderId = ((Number) created.get("id")).longValue();
        db.update("""
                UPDATE ride_orders
                SET origin_lng=?, origin_lat=?, dest_lng=?, dest_lat=?, version=1
                WHERE id=?
                """, originLng, originLat, destLng, destLat, orderId);
        BigDecimal amount = created.get("amount") instanceof BigDecimal b ? b : BigDecimal.ZERO;
        long estimatedAmountFen = amount.movePointRight(2).longValue();

        Map<String, Object> dispatch = new LinkedHashMap<>();
        try {
            DispatchEngine.CreateResult result = dispatchEngine.createTask(new DispatchEngine.CreateCommand(
                    Long.toString(orderId), 1L, cityCode, Long.toString(passenger.id()),
                    originLng, originLat, originAddress, destLng, destLat, destAddress,
                    distanceMeters, durationSeconds, estimatedAmountFen, null, null));
            dispatch.put("attempted", true);
            dispatch.put("status", 200);
            dispatch.put("body", ApiResponse.ok(Map.of(
                    "attemptId", result.task().attemptId(),
                    "driverId", result.task().driverId(),
                    "candidateCount", result.candidateCount(),
                    "replayed", result.replayed())));
        } catch (BizException ex) {
            dispatch.put("attempted", true);
            dispatch.put("status", ex.errorCode().httpStatus());
            dispatch.put("body", ApiResponse.fail(ex.errorCode(), ex.getMessage(), ex.data(), ex.details()));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", Long.toString(orderId));
        data.put("status", 1);
        data.put("statusName", "待接单");
        data.put("distanceMeters", distanceMeters);
        data.put("durationSeconds", durationSeconds);
        data.put("estimatedAmountFen", estimatedAmountFen);
        data.put("dispatch", dispatch);
        return ApiResponse.ok(data);
    }

    /** 旧版无版本号的取消请求仅作用于首版待接单，防止误取消刚接走的订单。 */
    @PostMapping("/api/passenger/orders/{orderId}/cancel")
    public ApiResponse<OrderBrief> cancelPassengerOrder(AuthContext context, @PathVariable String orderId) {
        if (!context.isPassenger()) throw new BizException(ErrorCode.FORBIDDEN);
        Long id = parseNumeric(orderId);
        if (id == null) throw new BizException(ErrorCode.ORDER_NOT_FOUND);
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

    private AuthService.User demoPassenger(long driverId) {
        // 每个演示司机绑定独立的演示乘客：否则多个司机共用一个乘客账号时，
        // 任一未完成订单都会触发 A 的“请先处理未完成订单”校验，造单看起来莫名 409。
        String username = "demo_p_" + driverId;
        List<Map<String, Object>> rows = db.queryForList(
                "SELECT id FROM ride_users WHERE username=? LIMIT 1", username);
        if (!rows.isEmpty()) {
            return auth.find(((Number) rows.get(0).get("id")).longValue());
        }
        return auth.register(username, UUID.randomUUID() + "-demo", "PASSENGER");
    }

    private void requireDriver(AuthContext context) {
        if (!context.isDriver()) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅司机账号可访问该接口");
        }
    }

    private static String trim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static double value(Double value, double fallback) {
        return value == null ? fallback : value;
    }

    private static int haversine(double lng1, double lat1, double lng2, double lat2) {
        double r = 6_371_000;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return (int) Math.round(2 * r * Math.asin(Math.sqrt(a)));
    }

    static double[] centerOf(String code, String name) {
        if ("XIAN".equals(code) || "610100".equals(code) || name.contains("西安")) {
            return new double[]{108.940174, 34.341568};
        }
        if ("110100".equals(code) || name.contains("北京")) {
            return new double[]{116.397428, 39.90923};
        }
        if ("310100".equals(code) || name.contains("上海")) {
            return new double[]{121.473701, 31.230416};
        }
        if ("330100".equals(code) || name.contains("杭州")) {
            return new double[]{120.15507, 30.274084};
        }
        if ("440300".equals(code) || name.contains("深圳")) {
            return new double[]{114.057868, 22.543099};
        }
        return null;
    }
}
