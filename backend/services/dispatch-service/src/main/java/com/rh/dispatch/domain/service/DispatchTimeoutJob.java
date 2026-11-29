package com.rh.dispatch.domain.service;

import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.model.TaskStatus;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * 派单超时扫描：司机 30s 未响应则任务置 {@code EXPIRED}。
 *
 * <p>Phase 1 只做到"过期即关闭"，不自动重派。Phase 3 会在这里接入
 * {@code ReassignPolicy}（半径递增 + 排除已拒司机 + 最多 3 轮）。</p>
 */
@Component
public class DispatchTimeoutJob {

    private static final Logger log = LoggerFactory.getLogger(DispatchTimeoutJob.class);

    private final DispatchTaskRepository taskRepository;

    public DispatchTimeoutJob(DispatchTaskRepository taskRepository) {
        this.taskRepository = taskRepository;
    }

    @Scheduled(fixedDelayString = "${rh.dispatch.timeout-scan-interval-ms:1000}")
    public void expireOverdueTasks() {
        List<DispatchTask> expired = taskRepository.findExpired(Instant.now(), 50);
        for (DispatchTask task : expired) {
            int updated = taskRepository.transition(task.id(), TaskStatus.PUSHED, TaskStatus.EXPIRED,
                    task.version(), Instant.now(), "TIMEOUT");
            if (updated > 0) {
                log.info("派单超时关闭 orderId={} attemptId={} driverId={}",
                        task.orderId(), task.attemptId(), task.driverId());
            }
        }
    }
}
