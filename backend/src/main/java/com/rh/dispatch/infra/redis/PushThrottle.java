package com.rh.dispatch.infra.redis;

import java.time.Duration;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.rh.common.cache.RedisGate;

/**
 * 位置推送节流：同一订单的 {@code DRIVER_LOCATION} 事件最多每 N 秒推一次。
 *
 * <p>
 * 司机 5s 上报一次 + 乘客端实时移动，如果不节流，SSE 会被位置事件淹没， 反而拖慢订单状态通知。
 * </p>
 */
@Component
public class PushThrottle {

    private final StringRedisTemplate redisTemplate;

    private final RedisGate gate;

    public PushThrottle(StringRedisTemplate redisTemplate, RedisGate gate) {
        this.redisTemplate = redisTemplate;
        this.gate = gate;
    }

    /** @return true 表示本次允许推送 */
    public boolean acquire(String orderId, long throttleMs) {
        // 缓存断连时允许推送，乘客仍能看到位置。
        return gate
            .execute(
                "push.throttle", () -> Boolean.TRUE.equals(redisTemplate.opsForValue()
                    .setIfAbsent("dispatch:push:loc:" + orderId, "1", Duration.ofMillis(Math.max(1L, throttleMs)))),
                true);
    }
}
