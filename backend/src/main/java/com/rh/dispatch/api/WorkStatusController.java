package com.rh.dispatch.api;

import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.dispatch.api.dto.DispatchDtos;
import com.rh.dispatch.api.dto.Requests;
import com.rh.dispatch.domain.model.DriverWorkStatus;
import com.rh.dispatch.domain.service.WorkStatusService;
import com.rh.web3.AuthContext;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 司机工作状态（02-002 开始接单 / 02-007 结束接单）。
 *
 * <p>路径沿用教师原文 {@code /api/work-status} 与 {@code /api/driver-user-work-status}
 * （原文该路径有排版疑点，按 service-catalog 附录 A.2 保留并登记）。</p>
 */
@RestController
public class WorkStatusController {

    private final WorkStatusService workStatusService;

    public WorkStatusController(WorkStatusService workStatusService) {
        this.workStatusService = workStatusService;
    }

    @GetMapping("/api/work-status")
    public ApiResponse<DispatchDtos.WorkStatusView> get(AuthContext auth) {
        requireDriver(auth);
        DriverWorkStatus status = workStatusService.get(auth.userId());
        return ApiResponse.ok(DispatchDtos.WorkStatusView.from(status,
                workStatusService.onlineSecondsToday(auth.userId()), workStatusService.latestClosure(auth.userId())));
    }

    @PutMapping("/api/driver-user-work-status")
    public ApiResponse<DispatchDtos.WorkStatusView> update(AuthContext auth,
                                                           @Valid @RequestBody Requests.WorkStatusRequest request) {
        requireDriver(auth);
        String target = request.workStatus() == null ? "" : request.workStatus().trim().toUpperCase();
        DriverWorkStatus status = switch (target) {
            case "ONLINE" -> workStatusService.goOnline(auth.userId(), request.expectedVersion());
            case "OFFLINE" -> workStatusService.goOffline(auth.userId(), request.expectedVersion());
            default -> throw BizException.ofField(ErrorCode.INVALID_PARAM, "workStatus",
                    "仅支持 ONLINE / OFFLINE");
        };
        return ApiResponse.ok(DispatchDtos.WorkStatusView.from(status,
                workStatusService.onlineSecondsToday(auth.userId()), workStatusService.latestClosure(auth.userId())));
    }

    private void requireDriver(AuthContext auth) {
        if (!auth.isDriver()) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅司机账号可操作工作状态");
        }
    }
}
