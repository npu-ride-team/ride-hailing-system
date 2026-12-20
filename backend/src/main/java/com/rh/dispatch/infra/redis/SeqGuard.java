package com.rh.dispatch.infra.redis;

import com.rh.common.cache.RedisGate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/** 只缓存已提交的最大上报序号，用于过期上报的客户端提示。合法性由司机行锁下的数据库记录判定。 */
@Component
public class SeqGuard {
    private static final DefaultRedisScript<Long> ADVANCE = new DefaultRedisScript<>("""
            local last = redis.call('GET', KEYS[1]) or '0'
            local seq = ARGV[1]
            if #seq > #last or (#seq == #last and seq > last) then
              redis.call('SET', KEYS[1], seq, 'EX', ARGV[2])
              return 1
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final RedisGate gate;

    public SeqGuard(StringRedisTemplate redis, RedisGate gate) {
        this.redis = redis;
        this.gate = gate;
    }

    public void remember(String driverId, long seq, Duration ttl) {
        RedisGate.afterCommit(() -> gate.execute("sequence.write",
                () -> redis.execute(ADVANCE, List.of(key(driverId)),
                        Long.toString(seq), Long.toString(ttl.toSeconds())), 0L));
    }

    public long lastSeq(String driverId) {
        return gate.execute("sequence.read", () -> {
            String value = redis.opsForValue().get(key(driverId));
            return value == null ? 0L : Long.parseLong(value);
        }, 0L);
    }

    private String key(String driverId) {
        return "dispatch:seq:" + driverId;
    }
}
