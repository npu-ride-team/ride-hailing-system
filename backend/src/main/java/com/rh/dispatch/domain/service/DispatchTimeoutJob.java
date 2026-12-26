package com.rh.dispatch.domain.service;

import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;

/**
 * 派单超时扫描：司机 30s 未响应则任务置 {@code EXPIRED}。
 *
 * 各订单独立事务关闭旧轮次、尝试下一位司机。
 */
@Component
public class DispatchTimeoutJob {

    private static final Logger LOG = LoggerFactory.getLogger(DispatchTimeoutJob.class);

    private final DispatchTaskRepository taskRepository;

    private final DispatchEngine engine;

    public DispatchTimeoutJob(DispatchTaskRepository taskRepository, DispatchEngine engine) {
        this.taskRepository = taskRepository;
        this.engine = engine;
    }

    @Scheduled(fixedDelayString = "${rh.dispatch.timeout-scan-interval-ms:1000}")
    public void expireOverdueTasks() {
        List<DispatchTask> expired = taskRepository.findExpired(Instant.now(), 50);
        for (DispatchTask task : expired) {
            try {
                engine.expire(task);
            } catch (RuntimeException ex) {
                LOG.warn("派单超时处理失败，下轮重试 attemptId={}", task.attemptId(), ex);
            }
        }
    }
}
