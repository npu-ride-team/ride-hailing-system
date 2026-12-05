package com.rh.dispatch.api;

import com.rh.common.api.ApiResponse;
import com.rh.dispatch.api.dto.DispatchDtos;
import com.rh.dispatch.api.dto.Requests;
import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.port.OrderBrief;
import com.rh.dispatch.domain.port.OrderPort;
import com.rh.dispatch.domain.service.DispatchEngine;
import com.rh.dispatch.domain.service.TrackService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 服务间接口（网关不暴露，需 {@code X-Internal-Token}，校验失败返回 404）。
 *
 * <ul>
 *   <li>{@code POST /internal/v1/dispatch/tasks}：A 建单后提交派单任务（IF-07）；</li>
 *   <li>{@code DELETE /internal/v1/dispatch/tasks/{orderId}}：A 接单/取消后停派（IF-07 撤销侧，G1）；</li>
 *   <li>{@code GET /internal/v1/measurements/{orderId}}：给 A 与 D 的行程事实（IF-09）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/internal/v1")
public class InternalDispatchController {

    private final DispatchEngine dispatchEngine;
    private final TrackService trackService;
    private final OrderPort orderPort;

    public InternalDispatchController(DispatchEngine dispatchEngine, TrackService trackService,
                                      OrderPort orderPort) {
        this.dispatchEngine = dispatchEngine;
        this.trackService = trackService;
        this.orderPort = orderPort;
    }

    @PostMapping("/dispatch/tasks")
    public ApiResponse<Map<String, Object>> create(@Valid @RequestBody Requests.CreateTaskRequest request) {
        String passengerId = request.passengerId();
        // 防御：若 A 传了订单号，尽量用订单里的乘客，避免把通知发给错的人
        OrderBrief order = orderPort.findById(request.orderId()).orElse(null);
        if (order != null && order.passengerId() != null) {
            passengerId = order.passengerId();
        }

        DispatchEngine.CreateResult result = dispatchEngine.createTask(new DispatchEngine.CreateCommand(
                request.orderId(),
                request.bizVersion(),
                request.cityCode(),
                passengerId,
                request.pickupLng(),
                request.pickupLat(),
                request.pickupAddress(),
                request.destLng(),
                request.destLat(),
                request.destAddress(),
                request.distanceMeters(),
                request.durationSeconds(),
                request.estimatedAmountFen(),
                request.ttlSeconds(),
                null));

        DispatchTask task = result.task();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("attemptId", task.attemptId());
        data.put("orderId", task.orderId());
        data.put("status", task.status().name());
        data.put("driverId", task.driverId());
        data.put("expiresAt", com.rh.common.time.Times.rfc3339(task.expiresAt()));
        data.put("candidateCount", result.candidateCount());
        data.put("replayed", result.replayed());
        return ApiResponse.ok(data);
    }

    @DeleteMapping("/dispatch/tasks/{orderId}")
    public ApiResponse<Map<String, Object>> cancel(@PathVariable String orderId,
                                                   @RequestParam(required = false, defaultValue = "CANCELLED")
                                                   String reason) {
        dispatchEngine.handleOrderCallback(orderId, reason);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", orderId);
        data.put("reason", reason);
        return ApiResponse.ok(data);
    }

    @GetMapping("/measurements/{orderId}")
    public ApiResponse<DispatchDtos.MeasurementView> measurement(@PathVariable String orderId) {
        TrackService.Measurement measurement = trackService.measurement(orderId);
        return ApiResponse.ok(new DispatchDtos.MeasurementView(
                measurement.available(),
                measurement.distanceMeters(),
                measurement.durationSeconds(),
                measurement.startPoint() == null ? null : new DispatchDtos.PointView(
                        measurement.startPoint().lngText(), measurement.startPoint().latText(), null),
                measurement.endPoint() == null ? null : new DispatchDtos.PointView(
                        measurement.endPoint().lngText(), measurement.endPoint().latText(), null),
                measurement.lastPoint() == null ? null : new DispatchDtos.PointView(
                        measurement.lastPoint().lngText(), measurement.lastPoint().latText(), null),
                measurement.pointCount(),
                measurement.measurementRef()));
    }
}
