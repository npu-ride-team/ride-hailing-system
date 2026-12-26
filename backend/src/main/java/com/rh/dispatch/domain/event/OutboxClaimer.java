package com.rh.dispatch.domain.event;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.rh.dispatch.infra.persistence.OutboxRepository;

/**
 * 抢占待发事件：在短事务内 {@code SELECT ... FOR UPDATE SKIP LOCKED} 并标记为 SENDING。
 *
 * <p>
 * 与"发送 HTTP"分离，避免把网络调用放进数据库事务（长事务会拖垮连接池）。
 * </p>
 */
@Component
public class OutboxClaimer {

    private static final int LOCK_SECONDS = 60;

    private final OutboxRepository repository;

    public OutboxClaimer(OutboxRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public List<OutboxEvent> claim(int limit) {
        Instant now = Instant.now();
        List<OutboxEvent> events = repository.lockPending(limit, now);
        if (events.isEmpty()) {
            return List.of();
        }
        repository.markSending(events.stream().map(OutboxEvent::id).toList(),
            now.plus(LOCK_SECONDS, ChronoUnit.SECONDS));
        return events;
    }
}
