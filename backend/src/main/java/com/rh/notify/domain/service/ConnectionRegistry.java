package com.rh.notify.domain.service;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.rh.common.id.Ulid;
import com.rh.common.time.Times;
import com.rh.notify.domain.model.TicketClaims;

/**
 * SSE 连接注册表（单实例内存实现）。
 *
 * <p>
 * 键为 {@code (userId, role)}：同一用户可以有多个标签页/终端同时在线，推送时全部发送。 写入失败即视为断开并移除，避免"僵尸 emitter"堆积。
 * </p>
 *
 * <p>
 * 多实例部署时这里需换成 Redis Pub/Sub 广播；接口收敛在本类，替换不影响 controller。
 * </p>
 */
@Component
public class ConnectionRegistry {

    private static final Logger LOG = LoggerFactory.getLogger(ConnectionRegistry.class);

    public record ConnectionKey(String userId, String role) {
    }

    @FunctionalInterface
    public interface SessionCheck {
        boolean active(String sessionRef, String userId);
    }

    private static final class Stream extends SseEmitter {
        final String sessionRef;

        Stream(String sessionRef) {
            super(0L);
            this.sessionRef = sessionRef;
        }
    }

    private final SessionCheck sessionCheck;
    private final Map<ConnectionKey, Set<Stream>> connections = new ConcurrentHashMap<>();
    private final AtomicInteger totalConnections = new AtomicInteger();

    public ConnectionRegistry(Optional<SessionCheck> sessionCheck) {
        // 只有独立的网关身份模式不引用本机会话。单体拒绝升级前未绑定会话的旧票据。
        this.sessionCheck = sessionCheck.orElse((ref, user) -> ref == null);
    }

    public boolean accepts(TicketClaims claims) {
        return sessionCheck.active(claims.sessionRef(), claims.userId());
    }

    public SseEmitter register(TicketClaims claims) {
        var key = new ConnectionKey(claims.userId(), claims.role());
        // 0 = 不超时：SSE 由心跳保活，不靠容器超时断开
        Stream emitter = new Stream(claims.sessionRef());
        String connectionId = Ulid.newId("conn");

        connections.compute(key, (k, current) -> {
            var set = current == null ? new CopyOnWriteArraySet<Stream>() : current;
            set.add(emitter);
            totalConnections.incrementAndGet();
            return set;
        });

        emitter.onCompletion(() -> remove(key, emitter));
        emitter.onTimeout(() -> remove(key, emitter));
        emitter.onError(throwable -> remove(key, emitter));

        boolean ok = sendTo(key, emitter, "CONNECTED", connectionId,
            Map.of("connectionId", connectionId, "serverTime", Times.rfc3339(Instant.now()), "role", key.role()));

        LOG.info("SSE 连接建立 userId={} role={} connectionId={} total={} connected={}", key.userId(), key.role(),
            connectionId, totalConnections.get(), ok);
        return emitter;
    }

    /** @return 送达的连接数（0 表示终端离线） */
    public int sendToUser(String userId, String role, String eventId, String eventType, Object payload) {
        ConnectionKey key = new ConnectionKey(userId, role);
        Set<Stream> set = connections.get(key);
        if (set == null || set.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        for (Stream emitter : set) {
            if (sendTo(key, emitter, eventType, eventId, payload)) {
                delivered++;
            }
        }
        return delivered;
    }

    public void heartbeat() {
        String serverTime = Times.rfc3339(Instant.now());
        int sent = 0;
        for (Map.Entry<ConnectionKey, Set<Stream>> entry : connections.entrySet()) {
            for (Stream emitter : entry.getValue()) {
                if (sendTo(entry.getKey(), emitter, "HEARTBEAT", null, Map.of("serverTime", serverTime))) {
                    sent++;
                }
            }
        }
        if (sent > 0) {
            LOG.debug("心跳已发送 {} 个连接", sent);
        }
    }

    public void closeSession(String userId, String role, String sessionRef) {
        ConnectionKey key = new ConnectionKey(userId, role);
        Set<Stream> set = connections.get(key);
        if (set == null) {
            return;
        }
        for (Stream emitter : set) {
            if (Objects.equals(sessionRef, emitter.sessionRef)) {
                close(key, emitter);
            }
        }
    }

    private void close(ConnectionKey key, Stream emitter) {
        remove(key, emitter);
        try {
            emitter.complete();
        } catch (IllegalStateException ignored) {
            // 客户端已关闭。
        }
    }

    public int connectionCount() {
        return totalConnections.get();
    }

    public int onlineUserCount() {
        return connections.size();
    }

    private boolean sendTo(ConnectionKey key, Stream emitter, String eventType, String eventId, Object payload) {
        // 每条业务事件发送前复核，空闲连接最晚下个心跳关闭，其他会话不受影响。
        if (!sessionCheck.active(emitter.sessionRef, key.userId())) {
            close(key, emitter);
            return false;
        }
        try {
            SseEmitter.SseEventBuilder builder = SseEmitter.event().name(eventType);
            if (eventId != null) {
                builder.id(eventId);
            }
            builder.data(payload, MediaType.APPLICATION_JSON);
            emitter.send(builder);
            return true;
        } catch (IOException | IllegalStateException ex) {
            LOG.debug("SSE 发送失败，移除连接 event={} error={}", eventType, ex.getMessage());
            // 写入失败时容器负责异步错误通知，重复 completeWithError 会再次触发错误分发。
            remove(key, emitter);
            return false;
        }
    }

    private void remove(ConnectionKey key, Stream emitter) {
        connections.computeIfPresent(key, (k, set) -> {
            if (set.remove(emitter)) {
                totalConnections.decrementAndGet();
            }
            return set.isEmpty() ? null : set;
        });
    }
}
