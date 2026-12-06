package com.rh.dispatch.domain.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.dispatch.domain.port.NotifyPort;
import com.rh.dispatch.infra.persistence.OutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 发件箱投递器：每 300ms 抢占一批待发事件并投递给 notify-service。
 *
 * <p>重试策略：第 n 次失败退避 {@code min(2^n, 300)} 秒，累计 8 次转 {@code DEAD} 并告警日志，
 * 由人工处理（演示阶段用日志 + 监控指标即可）。</p>
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int MAX_RETRY = 8;
    private static final int BATCH = 30;

    private final OutboxClaimer claimer;
    private final OutboxRepository repository;
    private final NotifyPort notifyPort;
    private final ObjectMapper objectMapper;

    public OutboxRelay(OutboxClaimer claimer, OutboxRepository repository, NotifyPort notifyPort,
                       ObjectMapper objectMapper) {
        this.claimer = claimer;
        this.repository = repository;
        this.notifyPort = notifyPort;
        this.objectMapper = objectMapper;
    }

    @Scheduled(fixedDelayString = "${rh.dispatch.outbox-interval-ms:300}")
    public void dispatch() {
        List<OutboxEvent> events;
        try {
            events = claimer.claim(BATCH);
        } catch (RuntimeException ex) {
            log.warn("抢占发件箱失败: {}", ex.getMessage());
            return;
        }

        for (OutboxEvent event : events) {
            try {
                send(event);
                repository.markSent(event.id());
            } catch (Exception ex) {
                handleFailure(event, ex);
            }
        }
    }

    /** 回收进程崩溃遗留的 SENDING（每分钟一次）。 */
    @Scheduled(fixedDelay = 60_000)
    public void reclaim() {
        try {
            int count = repository.reclaimStuck(Instant.now());
            if (count > 0) {
                log.warn("回收 SENDING 超时事件 {} 条", count);
            }
        } catch (RuntimeException ex) {
            log.warn("回收发件箱失败: {}", ex.getMessage());
        }
    }

    private void send(OutboxEvent event) throws Exception {
        if (OutboxService.DEST_ORDER.equals(event.destination())) {
            // G2 未确认（A 侧尚未提供 dispatch-result 端点）：不静默丢弃，也不无限重试
            throw new IllegalStateException("ORDER 目标尚未启用（依赖 G2 契约确认）");
        }

        JsonNode envelope = objectMapper.readTree(event.payloadJson());
        JsonNode targetsNode = envelope.path("targets");
        List<NotifyPort.Target> targets = new ArrayList<>();
        if (targetsNode.isArray()) {
            for (JsonNode node : targetsNode) {
                targets.add(new NotifyPort.Target(node.path("userId").asText(), node.path("role").asText("DRIVER")));
            }
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> payload = objectMapper.convertValue(envelope.path("payload"), Map.class);

        NotifyPort.Command command = new NotifyPort.Command(
                event.eventId(),
                event.eventType(),
                envelope.path("orderId").asText(null),
                envelope.path("bizVersion").asLong(0L),
                targets,
                payload);

        NotifyPort.Receipt receipt = notifyPort.push(command);
        log.debug("推送完成 eventId={} delivered={} offline={} replayed={}",
                event.eventId(), receipt.delivered(), receipt.offline(), receipt.replayed());
    }

    private void handleFailure(OutboxEvent event, Exception ex) {
        int retry = event.retryCount() + 1;
        String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        if (retry >= MAX_RETRY) {
            repository.markDead(event.id(), message);
            log.error("事件投递失败已转 DEAD eventId={} type={} error={}",
                    event.eventId(), event.eventType(), message);
            return;
        }
        long backoffSeconds = Math.min((long) Math.pow(2, retry), 300L);
        repository.markFailed(event.id(), retry, Instant.now().plus(backoffSeconds, ChronoUnit.SECONDS), message);
        log.warn("事件投递失败将重试 eventId={} retry={} backoff={}s error={}",
                event.eventId(), retry, backoffSeconds, message);
    }
}
