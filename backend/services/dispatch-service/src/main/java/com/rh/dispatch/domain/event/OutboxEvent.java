package com.rh.dispatch.domain.event;

import java.time.Instant;

/** 发件箱事件（t_event_outbox 的一行）。 */
public record OutboxEvent(
        long id,
        String eventId,
        String destination,
        String eventType,
        String aggregateId,
        Long aggregateVersion,
        String payloadJson,
        String status,
        int retryCount,
        Instant nextRetryAt) {
}
