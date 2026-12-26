package cn.npu.ride;

import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import cn.npu.ride.integration.BookingService;
import cn.npu.ride.integration.QuotedDispatchBridge;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

@RestController
@RequestMapping("/api")
public class RideController {
    private final AuthService auth;
    private final OrderService orders;
    private final JdbcTemplate db;
    private final QuotedDispatchBridge dispatch;
    private final BookingService booking;
    private final DriverEligibilityService eligibility;
    private final ApplicationAvailability availability;

    public RideController(AuthService auth, OrderService orders, JdbcTemplate db, QuotedDispatchBridge dispatch,
        DriverEligibilityService eligibility, ApplicationAvailability availability, BookingService booking) {
        this.booking = booking;
        this.availability = availability;
        this.eligibility = eligibility;
        this.auth = auth;
        this.orders = orders;
        this.db = db;
        this.dispatch = dispatch;
    }

    public record Register(String username, String password, String role, String nickname, String confirmPassword) {
    }

    public record Profile(String nickname) {
    }

    public record PasswordChange(String currentPassword, String newPassword, String confirmPassword) {
    }

    public record Login(@NotBlank @Size(max = 40) String username, @NotBlank @Size(max = 72) String password) {
    }

    public record Online(@NotNull Boolean online) {
    }

    public record CancelInput(@PositiveOrZero Long expectedVersion, @Size(max = 200) String reason) {
    }

    @PostMapping("/orders/{id}/redispatch")
    public Object redispatch(@RequestHeader(value = "Authorization", required = false) String bearer,
        @PathVariable long id) {
        var passenger = auth.user(bearer);
        role(passenger, "PASSENGER");
        var order = orders.detail(passenger, id);
        require("WAITING".equals(order.get("status")), 409, "该订单不再等待接单");
        require(order.get("origin_lng") != null, 409, "该订单没有可用的上车点坐标");
        booking.renew(passenger, id);
        return dispatch.dispatch(order);
    }

    @GetMapping("/health")
    public ResponseEntity<?> health() {
        // Tomcat 已监听不代表索引升级、管理员初始化和其他启动任务已完成。
        if (availability.getReadinessState() != ReadinessState.ACCEPTING_TRAFFIC) {
            return ResponseEntity.status(503).body(Map.of("status", "NOT_READY"));
        }
        db.queryForObject("SELECT 1", Integer.class);
        return ResponseEntity.ok(Map.of("status", "UP", "mode", "local-integration", "payment", "SIMULATED"));
    }

    @GetMapping("/auth/username-available")
    public Map<String, Boolean> usernameAvailable(@RequestParam String username) {
        return Map.of("available", auth.usernameAvailable(username));
    }

    @PostMapping("/auth/register")
    public AuthService.User register(@RequestBody Register request) {
        return auth.register(request.username(), request.password(), request.role(), request.nickname(),
            request.confirmPassword());
    }

    @PutMapping("/auth/profile")
    public AuthService.User updateProfile(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestBody Profile request) {
        return auth.updateNickname(auth.user(bearer), request.nickname());
    }

    @PutMapping("/auth/password")
    public Map<String, Boolean> changePassword(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestBody PasswordChange request) {
        auth.changePassword(auth.user(bearer), request.currentPassword(), request.newPassword(),
            request.confirmPassword());
        return Map.of("changed", true);
    }

    @PostMapping("/auth/login")
    public Object login(@Valid @RequestBody Login r) {
        return auth.login(r.username(), r.password());
    }

    @PostMapping("/auth/logout")
    public void logout(@RequestHeader(value = "Authorization", required = false) String a) {
        auth.logout(a);
    }

    @GetMapping("/auth/me")
    public Object me(@RequestHeader(value = "Authorization", required = false) String a) {
        return auth.user(a);
    }

    @PostMapping("/auth/activity")
    public void activity(@RequestHeader("Authorization") String token) {
        auth.activity(token);
    }

    @GetMapping("/orders")
    public Object list(@RequestHeader(value = "Authorization", required = false) String a,
        @RequestParam(required = false) Long beforeId, @RequestParam(defaultValue = "100") int limit,
        @RequestParam(defaultValue = "false") boolean open) {
        return orders.list(auth.user(a), beforeId, limit, open);
    }

    @GetMapping("/orders/available")
    public Object available(@RequestHeader(value = "Authorization", required = false) String a) {
        return orders.available(auth.user(a));
    }

    @GetMapping("/orders/{id}")
    public Object detail(@RequestHeader(value = "Authorization", required = false) String a, @PathVariable long id) {
        return orders.detail(auth.user(a), id);
    }

    @GetMapping("/orders/{id}/events")
    public Object events(@RequestHeader(value = "Authorization", required = false) String a, @PathVariable long id) {
        return orders.events(auth.user(a), id);
    }

    @PostMapping("/orders/{id}/cancel")
    public Object cancel(@RequestHeader(value = "Authorization", required = false) String bearer, @PathVariable long id,
        @RequestParam(required = false) Long expectedVersion, @RequestParam(required = false) String reason,
        @Valid @RequestBody(required = false) CancelInput input) {
        var user = auth.user(bearer);
        // 新页面使用 JSON，避免把用户填写的原因写进 URL。旧客户端可继续传查询参数和空对象。
        if (input != null && (input.expectedVersion() != null || input.reason() != null)) {
            require(expectedVersion == null && reason == null, 400, "请勿混用两种取消参数");
            require(input.expectedVersion() != null, 400, "请刷新后确认订单版本");
            return orders.cancel(user, id, input.expectedVersion(), input.reason());
        }
        if (expectedVersion == null) {
            return orders.cancelWaiting(user, id, reason);
        }
        return orders.cancel(user, id, expectedVersion, reason);
    }

    @PostMapping("/orders/{id}/{action}")
    public Object action(@RequestHeader(value = "Authorization", required = false) String bearer, @PathVariable long id,
        @PathVariable String action) {
        var user = auth.user(bearer);
        require(!"pay".equals(action), 409, "请在支付与钱包中核对账单后支付");
        return orders.action(user, id, action);
    }

    @PutMapping("/driver/online")
    public Object online(@RequestHeader(value = "Authorization", required = false) String a,
        @Valid @RequestBody Online r) {
        orders.online(auth.user(a), r.online());
        return auth.user(a);
    }

    @GetMapping("/admin/drivers")
    public Object drivers(@RequestHeader(value = "Authorization", required = false) String bearer) {
        role(auth.user(bearer), "ADMIN");
        return eligibility.drivers();
    }

    public record Approval(String plateNo, String vehicleType, @Size(max = 240) String feedback,
        @Size(max = 36) String applicationId) {
    }

    @PostMapping("/admin/drivers/{id}/approve")
    public Object approve(@RequestHeader(value = "Authorization", required = false) String bearer,
        @PathVariable long id, @Valid @RequestBody(required = false) Approval vehicle) {
        var reviewer = auth.user(bearer);
        role(reviewer, "ADMIN");
        return eligibility.approveAndBind(id, vehicle == null ? null : vehicle.plateNo(),
            vehicle == null ? null : vehicle.vehicleType(), reviewer.id(), vehicle == null ? null : vehicle.feedback(),
            vehicle == null ? null : vehicle.applicationId());
    }
}
