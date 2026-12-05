package com.rh.dispatch.api;

import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.dispatch.domain.model.TaskStatus;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import com.rh.dispatch.infra.persistence.OutboxRepository;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;
import com.rh.web3.AuthContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 派单监控（{@code [补充]}，仅管理端）。
 *
 * <p>实时链路的"眼睛"：在线司机数、各状态任务数、发件箱积压与死信。演示时用来证明
 * 派单与推送不是"看起来成功了"。</p>
 */
@RestController
public class DispatchMonitorController {

    private final WorkStatusRepository workStatusRepository;
    private final DispatchTaskRepository taskRepository;
    private final OutboxRepository outboxRepository;

    public DispatchMonitorController(WorkStatusRepository workStatusRepository,
                                     DispatchTaskRepository taskRepository,
                                     OutboxRepository outboxRepository) {
        this.workStatusRepository = workStatusRepository;
        this.taskRepository = taskRepository;
        this.outboxRepository = outboxRepository;
    }

    @GetMapping("/api/dispatch/monitor")
    public ApiResponse<Map<String, Object>> monitor(AuthContext auth) {
        if (!auth.isAdmin()) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅管理端可查看派单监控");
        }

        Map<String, Object> tasks = new LinkedHashMap<>();
        for (TaskStatus status : TaskStatus.values()) {
            tasks.put(status.name(), taskRepository.countByStatus(status));
        }

        Map<String, Object> outbox = new LinkedHashMap<>();
        outbox.put("pending", outboxRepository.countByStatus("NEW"));
        outbox.put("sending", outboxRepository.countByStatus("SENDING"));
        outbox.put("dead", outboxRepository.countByStatus("DEAD"));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("onlineDrivers", workStatusRepository.countOnline());
        data.put("tasks", tasks);
        data.put("outbox", outbox);
        data.put("serverTime", com.rh.common.time.Times.rfc3339(java.time.Instant.now()));
        return ApiResponse.ok(data);
    }
}
