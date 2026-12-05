package com.rh.notify.domain.model;

import java.util.List;
import java.util.Map;

/** 推送命令与投递回执。 */
public record PushCommand(
        String eventId,
        String eventType,
        String orderId,
        Long bizVersion,
        String producer,
        List<Target> targets,
        Map<String, Object> payload) {

    public record Target(String userId, String role) {
    }

    public record Receipt(int accepted, int delivered, int offline, boolean replayed) {
    }
}
