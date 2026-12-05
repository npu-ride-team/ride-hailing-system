package com.rh.notify.infra.redis;

import com.rh.notify.config.NotifyProperties;
import com.rh.notify.domain.model.TicketClaims;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 一次性连接票据（Redis 实现）。
 *
 * <p>消费用 Lua 的 {@code GET + DEL} 保证原子性：并发两次 {@code /api/connect} 只有一次成功，
 * 失败方得到 401（ticket 已用）。TTL 到期后票据自然消失，不占用额外清理任务。</p>
 */
@Component
public class RedisTicketStore {

    private static final String KEY_PREFIX = "sse:ticket:";

    private static final String CONSUME_SCRIPT = """
            local value = redis.call('GET', KEYS[1])
            if not value then
              return nil
            end
            redis.call('DEL', KEYS[1])
            return value
            """;

    private static final DefaultRedisScript<String> CONSUME =
            new DefaultRedisScript<>(CONSUME_SCRIPT, String.class);

    private final StringRedisTemplate redisTemplate;
    private final NotifyProperties properties;
    private final java.util.concurrent.ConcurrentHashMap<String, LocalTicket> fallback =
            new java.util.concurrent.ConcurrentHashMap<>();

    private record LocalTicket(TicketClaims claims, java.time.Instant expiresAt) {
    }

    public RedisTicketStore(StringRedisTemplate redisTemplate, NotifyProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    public String issue(TicketClaims claims) {
        String ticket = UUID.randomUUID().toString().replace("-", "");
        try {
            redisTemplate.opsForValue().set(KEY_PREFIX + ticket, claims.encode(),
                    Duration.ofSeconds(properties.getTicketTtlSeconds()));
        } catch (RuntimeException ex) {
            // 单体本地开发允许不启动 Redis：票据退回进程内存储，仍保持一次性与 TTL 语义。
            fallback.put(ticket, new LocalTicket(claims,
                    java.time.Instant.now().plusSeconds(properties.getTicketTtlSeconds())));
        }
        return ticket;
    }

    public Optional<TicketClaims> consume(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return Optional.empty();
        }
        LocalTicket local = fallback.remove(ticket);
        if (local != null) {
            return local.expiresAt().isAfter(java.time.Instant.now())
                    ? Optional.of(local.claims()) : Optional.empty();
        }
        try {
            String raw = redisTemplate.execute(CONSUME, List.of(KEY_PREFIX + ticket));
            return Optional.ofNullable(TicketClaims.decode(raw));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }
}
