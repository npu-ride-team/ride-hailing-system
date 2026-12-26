package com.rh.dispatch.api;

import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.dispatch.api.dto.DispatchDtos;
import com.rh.dispatch.api.dto.Requests;
import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.service.DispatchEngine;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import com.rh.web3.AuthContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** 司机端派单任务：查询当前任务、拒单。 */
@RestController
public class DispatchTaskController {

    private final DispatchTaskRepository taskRepository;
    private final DispatchEngine dispatchEngine;

    public DispatchTaskController(DispatchTaskRepository taskRepository, DispatchEngine dispatchEngine) {
        this.taskRepository = taskRepository;
        this.dispatchEngine = dispatchEngine;
    }

    /** 无任务时 {@code data=null}（前端据此关闭弹窗），不用 404。 */
    @GetMapping("/api/dispatch/tasks/current")
    public ApiResponse<DispatchDtos.TaskView> current(AuthContext auth) {
        if (!auth.isDriver()) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅司机账号可查看派单任务");
        }
        DispatchDtos.TaskView view = taskRepository.findPushedForDriver(auth.userId())
                .map(this::view)
                .orElse(null);
        return ApiResponse.ok(view);
    }

    @PostMapping("/api/dispatch/tasks/{attemptId}/reject")
    public ApiResponse<Map<String, Object>> reject(AuthContext auth,
                                                   @PathVariable String attemptId,
                                                   @RequestBody(required = false) Requests.RejectRequest request) {
        if (!auth.isDriver()) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅司机账号可拒单");
        }
        String reason = request == null || request.reasonCode() == null ? "DRIVER_REJECT" : request.reasonCode();
        DispatchEngine.RejectResult result = dispatchEngine.reject(auth.userId(), attemptId, reason);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("reassigned", result.reassigned());
        data.put("nextAttemptId", result.nextAttemptId());
        data.put("closed", result.closed());
        return ApiResponse.ok(data);
    }

    /** 便于排障：返回任务详情（仅本人）。 */
    @GetMapping("/api/dispatch/tasks/{attemptId}")
    public ApiResponse<DispatchDtos.TaskView> detail(AuthContext auth, @PathVariable String attemptId) {
        DispatchTask task = taskRepository.findByAttemptId(attemptId)
                .orElseThrow(() -> new BizException(ErrorCode.TASK_NOT_FOUND));
        if (!auth.isAdmin() && !task.driverId().equals(auth.userId())) {
            throw new BizException(ErrorCode.RESOURCE_NOT_OWNED);
        }
        return ApiResponse.ok(view(task));
    }

    private DispatchDtos.TaskView view(DispatchTask task) {
        return DispatchDtos.TaskView.from(task, taskRepository.requiredVehicleType(task.orderId()));
    }
}
