package com.rh.dispatch.domain.port;

import java.util.List;
import java.util.Map;

/** 推送（IF-10/18）。提供方：C 的 notify-service（本侧真实 HTTP 实现）。 */
public interface NotifyPort {

    record Target(String userId, String role) {
    }

    record Command(String eventId, String eventType, String orderId, Long bizVersion,
                   List<Target> targets, Map<String, Object> payload) {
    }

    record Receipt(int accepted, int delivered, int offline, boolean replayed) {
    }

    Receipt push(Command command);
}
