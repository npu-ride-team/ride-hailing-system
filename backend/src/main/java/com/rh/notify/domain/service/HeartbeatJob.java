package com.rh.notify.domain.service;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.rh.notify.infra.persistence.NotifyEventRepository;

/**
 * 保活与清理。
 *
 * <p>
 * 心跳必须独立定时器：它只写 SSE 通道，与业务推送互不影响；客户端把 3 个心跳周期 （45s）作为"假死"判定阈值，超时即主动断开重连并补查真实状态。
 * </p>
 */
@Component
public class HeartbeatJob {

    private static final Logger LOG = LoggerFactory.getLogger(HeartbeatJob.class);

    private final ConnectionRegistry registry;
    private final NotifyEventRepository eventRepository;

    public HeartbeatJob(ConnectionRegistry registry, NotifyEventRepository eventRepository) {
        this.registry = registry;
        this.eventRepository = eventRepository;
    }

    @Scheduled(fixedDelayString = "#{${rh.notify.heartbeat-seconds:15} * 1000}")
    public void heartbeat() {
        registry.heartbeat();
    }

    /** 每日清理过期事件（演示期保留 7 天）。 */
    @Scheduled(cron = "0 30 4 * * *", zone = "Asia/Shanghai")
    public void purgeExpiredEvents() {
        try {
            int removed = eventRepository.purgeExpired(Instant.now());
            if (removed > 0) {
                LOG.info("清理过期推送事件 {} 条", removed);
            }
        } catch (RuntimeException ex) {
            LOG.warn("清理过期事件失败: {}", ex.getMessage());
        }
    }
}
