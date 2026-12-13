package cn.npu.dlab;

import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
class Traffic {
    private static final DefaultRedisScript<Long> LIMIT = new DefaultRedisScript<>("""
            local n = redis.call('incr', KEYS[1])
            if n == 1 then redis.call('pexpire', KEYS[1], 10000) end
            return n
            """, Long.class);
    private final StringRedisTemplate redis;
    Traffic(StringRedisTemplate redis) { this.redis = redis; }

    String channelResult(String kind, String id) {
        String result = redis.opsForValue().get("d:fixture:" + kind + ":" + id);
        return "SUCCESS".equals(result) || "FAILED".equals(result) ? result : "UNKNOWN";
    }

    boolean allow(String operation, long actor, int limit) {
        Long count = redis.execute(LIMIT, List.of("d:window:" + operation + ":" + actor));
        return count != null && count <= limit;
    }
    // Only the fixed, non-personal fixture is cacheable. Never cache prices, identity or balances.
    String cachedRoute() { return redis.opsForValue().get("d:fixture:demo-route"); }
    void cacheRoute(String route) {
        redis.opsForValue().set("d:fixture:demo-route", route, Duration.ofSeconds(5));
    }
}
