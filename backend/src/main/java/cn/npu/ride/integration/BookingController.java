package cn.npu.ride.integration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;

import cn.npu.ride.AuthService;
import cn.npu.ride.AuthService.User;
import cn.npu.ride.DriverStep;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

@RestController
public class BookingController {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(BookingController.class);
    private final BookingService booking;
    private final LocalOrderPort port;
    private final OrderQueries queries;
    private final AuthService auth;

    public BookingController(BookingService booking, LocalOrderPort port, OrderQueries queries, AuthService auth) {
        this.booking = booking;
        this.port = port;
        this.queries = queries;
        this.auth = auth;
    }

    public record Quote(@NotBlank String routeId, @NotBlank String cityCode, @NotBlank String carType) {
    }

    public record Cancel(@NotNull @PositiveOrZero Long expectedVersion, String reasonCode, String reason) {
    }

    public record Resolution(@Positive long orderId, int targetStatus, @NotBlank String reason,
        @NotNull @PositiveOrZero Long expectedVersion) {
    }

    private User mobile(String token) {
        User user = auth.user(token);
        require(!user.role().equals("ADMIN"), 403, "请使用管理端接口");
        return user;
    }

    private User admin(String token) {
        User user = auth.user(token);
        role(user, "ADMIN");
        return user;
    }

    @PostMapping("/api/order/quote")
    public ApiResponse<?> quote(@RequestHeader("Authorization") String token, @Valid @RequestBody Quote request) {
        return ApiResponse
            .ok(booking.quote(auth.user(token), request.routeId(), request.cityCode(), request.carType()));
    }

    @PostMapping("/api/order/add")
    public ApiResponse<?> add(@RequestHeader("Authorization") String token,
        @RequestHeader(value = "Idempotency-Key", required = false) String key,
        @Valid @RequestBody BookingService.Booking request) {
        var user = auth.user(token);
        var created = booking.create(user, key, request);
        if (!created.replay()) {
            try {
                booking.dispatch(user, created.id());
            } catch (BizException ex) {
                if (ex.errorCode() != ErrorCode.NO_DRIVER_AVAILABLE) {
                    LOG.warn("已建单，等待后台补派 orderId={}", created.id(), ex);
                }
            } catch (RuntimeException ex) {
                LOG.warn("已建单，等待后台补派 orderId={}", created.id(), ex);
            }
        }
        return ApiResponse.ok(queries.detail(user, created.id()));
    }

    @PostMapping("/api/order/{id}/dispatch")
    public ApiResponse<?> retry(@RequestHeader("Authorization") String token, @PathVariable long id) {
        var user = auth.user(token);
        booking.renew(user, id);
        try {
            booking.dispatch(user, id);
        } catch (BizException ex) {
            if (ex.errorCode() != ErrorCode.NO_DRIVER_AVAILABLE) {
                throw ex;
            }
        }
        return ApiResponse.ok(queries.detail(user, id));
    }

    @PostMapping("/api/order/{id}/cancel")
    public ApiResponse<?> cancel(@RequestHeader("Authorization") String token, @PathVariable long id,
        @Valid @RequestBody Cancel request) {
        return ApiResponse.ok(port.cancel(mobile(token), id, request.expectedVersion(), request.reason()));
    }

    @GetMapping("/api/order/{id}/actions")
    public ApiResponse<?> actions(@RequestHeader("Authorization") String token, @PathVariable long id) {
        var user = mobile(token);
        var order = queries.detail(user, id);
        var result = new ArrayList<Map<String, Object>>();
        if ("DRIVER".equals(user.role())) {
            String next = Arrays.stream(DriverStep.values())
                .filter(step -> LocalOrderPort.statusNumber(step.from) == (int)order.get("status"))
                .map(DriverStep::name).findFirst().orElse("");
            if ("REQUEST_PAY".equals(next) && order.containsKey("estimatedAmountFen") && !booking.billed(id)) {
                result.add(Map.of("action", next, "allowed", false, "reason", "账单待核对，请联系管理员"));
            } else if (!next.isEmpty()) {
                result.add(Map.of("action", next, "allowed", true, "reason", ""));
            }
        }
        boolean allowed = Boolean.TRUE.equals(order.get("canCancel"));
        result.add(Map.of("action", "CANCEL", "allowed", allowed, "reason", allowed ? "" : "当前状态无法取消"));
        return ApiResponse.ok(result);
    }

    @GetMapping("/api/order/get-all-orders")
    public ApiResponse<?> history(@RequestHeader("Authorization") String token,
        @ModelAttribute OrderQueries.Filter filter) {
        return ApiResponse.ok(queries.list(mobile(token), filter));
    }

    @GetMapping("/api/order/{id}/detail")
    public ApiResponse<?> detail(@RequestHeader("Authorization") String token, @PathVariable long id) {
        return ApiResponse.ok(queries.detail(mobile(token), id));
    }

    @GetMapping("/dev-api/order/list")
    public ApiResponse<?> list(@RequestHeader(value = "Authorization", required = false) String token,
        @ModelAttribute OrderQueries.Filter filter) {
        return ApiResponse.ok(queries.list(admin(token), filter));
    }

    @GetMapping("/dev-api/order/detail")
    public ApiResponse<?> adminDetail(@RequestHeader(value = "Authorization", required = false) String token,
        @RequestParam long orderId) {
        return ApiResponse.ok(queries.detail(admin(token), orderId));
    }

    @PutMapping("/dev-api/order/status")
    public ApiResponse<?> resolve(@RequestHeader(value = "Authorization", required = false) String token,
        @Valid @RequestBody Resolution request) {
        var user = admin(token);
        require(request.targetStatus() == 9, 409, "管理端仅支持上车前异常取消");
        return ApiResponse.ok(port.cancel(user, request.orderId(), request.expectedVersion(), request.reason()));
    }
}
