package com.rh.dispatch.infra.redis;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 位置推送节流：同一订单的 {@code DRIVER_LOCATION} 事件最多每 N 秒推一次。
 *
 * <p>司机 5s 上报一次 + 乘客端实时移动，如果不节流，SSE 会被位置事件淹没，
 * 反而拖慢订单状态通知。</p>
 */
@Component
public class PushThrottle {

    private final StringRedisTemplate redisTemplate;

    public PushThrottle(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /** @return true 表示本次允许推送 */
    public boolean acquire(String orderId, long throttleMs) {
        long seconds = Math.max(1L, throttleMs / 1000L);
        try {
            Boolean acquired = redisTemplate.opsForValue()
                    .setIfAbsent("dispatch:push:loc:" + orderId, "1", Duration.ofSeconds(seconds));
            return Boolean.TRUE.equals(acquired);
        } catch (RuntimeException ex) {
            // Redis 不可用时不节流：宁可多推，也不要让乘客看不到车
            return true;
        }
    }
}
