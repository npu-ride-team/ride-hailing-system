package com.rh.notify.domain.service;

import com.rh.common.id.Ulid;
import com.rh.common.time.Times;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * SSE 连接注册表（单实例内存实现）。
 *
 * <p>键为 {@code (userId, role)}：同一用户可以有多个标签页/终端同时在线，推送时全部发送。
 * 写入失败即视为断开并移除，避免"僵尸 emitter"堆积。</p>
 *
 * <p>多实例部署时这里需换成 Redis Pub/Sub 广播；接口收敛在本类，替换不影响 controller。</p>
 */
@Component
public class ConnectionRegistry {

    private static final Logger log = LoggerFactory.getLogger(ConnectionRegistry.class);

    public record ConnectionKey(String userId, String role) {
    }

    private final Map<ConnectionKey, Set<SseEmitter>> connections = new ConcurrentHashMap<>();
    private final AtomicInteger totalConnections = new AtomicInteger();

    public SseEmitter register(ConnectionKey key) {
        // 0 = 不超时：SSE 由心跳保活，不靠容器超时断开
        SseEmitter emitter = new SseEmitter(0L);
        String connectionId = Ulid.newId("conn");

        Set<SseEmitter> set = connections.computeIfAbsent(key, k -> new CopyOnWriteArraySet<>());
        set.add(emitter);
        totalConnections.incrementAndGet();

        emitter.onCompletion(() -> remove(key, emitter));
        emitter.onTimeout(() -> remove(key, emitter));
        emitter.onError(throwable -> remove(key, emitter));

        boolean ok = sendTo(key, emitter, "CONNECTED", connectionId, Map.of(
                "connectionId", connectionId,
                "serverTime", Times.rfc3339(Instant.now()),
                "role", key.role()));

        log.info("SSE 连接建立 userId={} role={} connectionId={} total={} connected={}",
                key.userId(), key.role(), connectionId, totalConnections.get(), ok);
        return emitter;
    }

    /** @return 送达的连接数（0 表示终端离线） */
    public int sendToUser(String userId, String role, String eventId, String eventType, Object payload) {
        ConnectionKey key = new ConnectionKey(userId, role);
        Set<SseEmitter> set = connections.get(key);
        if (set == null || set.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        for (SseEmitter emitter : set) {
            if (sendTo(key, emitter, eventType, eventId, payload)) {
                delivered++;
            }
        }
        return delivered;
    }

    public void heartbeat() {
        String serverTime = Times.rfc3339(Instant.now());
        int sent = 0;
        for (Map.Entry<ConnectionKey, Set<SseEmitter>> entry : connections.entrySet()) {
            for (SseEmitter emitter : entry.getValue()) {
                if (sendTo(entry.getKey(), emitter, "HEARTBEAT", null, Map.of("serverTime", serverTime))) {
                    sent++;
                }
            }
        }
        if (sent > 0) {
            log.debug("心跳已发送 {} 个连接", sent);
        }
    }

    public void closeUser(String userId, String role) {
        ConnectionKey key = new ConnectionKey(userId, role);
        Set<SseEmitter> set = connections.get(key);
        if (set == null) {
            return;
        }
        for (SseEmitter emitter : set) {
            try {
                emitter.complete();
            } catch (RuntimeException ignored) {
                // 已断开
            }
            remove(key, emitter);
        }
    }

    public int connectionCount() {
        return totalConnections.get();
    }

    public int onlineUserCount() {
        return connections.size();
    }

    private boolean sendTo(ConnectionKey key, SseEmitter emitter, String eventType, String eventId,
                           Object payload) {
        try {
            SseEmitter.SseEventBuilder builder = SseEmitter.event().name(eventType);
            if (eventId != null) {
                builder.id(eventId);
            }
            builder.data(payload, MediaType.APPLICATION_JSON);
            emitter.send(builder);
            return true;
        } catch (IOException | IllegalStateException ex) {
            log.debug("SSE 发送失败，移除连接 event={} error={}", eventType, ex.getMessage());
            try {
                emitter.completeWithError(ex);
            } catch (RuntimeException ignored) {
                // 已关闭
            }
            remove(key, emitter);
            return false;
        }
    }

    private void remove(ConnectionKey key, SseEmitter emitter) {
        Set<SseEmitter> set = connections.get(key);
        if (set == null) {
            return;
        }
        if (set.remove(emitter)) {
            totalConnections.decrementAndGet();
        }
        if (set.isEmpty()) {
            connections.remove(key, set);
        }
    }
}
