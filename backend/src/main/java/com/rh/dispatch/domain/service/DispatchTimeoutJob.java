package com.rh.dispatch.domain.service;

import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * 派单超时扫描：司机 30s 未响应则任务置 {@code EXPIRED}，并触发下一轮重派
 * （半径递增 + 排除已拒/已超时司机，最多 {@code rh.dispatch.max-rounds} 轮）。
 *
 * <p>具体迁移与重派逻辑在 {@link DispatchEngine#expireOverdue(DispatchTask)} 中，
 * 每个任务单独一个事务，单项失败不影响同一批其他任务。</p>
 */
@Component
public class DispatchTimeoutJob {

    private static final Logger log = LoggerFactory.getLogger(DispatchTimeoutJob.class);

    private final DispatchTaskRepository taskRepository;
    private final DispatchEngine dispatchEngine;

    public DispatchTimeoutJob(DispatchTaskRepository taskRepository, DispatchEngine dispatchEngine) {
        this.taskRepository = taskRepository;
        this.dispatchEngine = dispatchEngine;
    }

    @Scheduled(fixedDelayString = "${rh.dispatch.timeout-scan-interval-ms:1000}")
    public void expireOverdueTasks() {
        List<DispatchTask> expired = taskRepository.findExpired(Instant.now(), 50);
        for (DispatchTask task : expired) {
            try {
                dispatchEngine.expireOverdue(task);
            } catch (RuntimeException ex) {
                log.warn("派单超时处理失败 orderId={} attemptId={} error={}",
                        task.orderId(), task.attemptId(), ex.getMessage());
            }
        }
    }
}
