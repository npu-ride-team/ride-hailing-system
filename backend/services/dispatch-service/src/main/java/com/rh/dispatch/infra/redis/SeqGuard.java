package com.rh.dispatch.infra.redis;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 位置序号守卫（Lua 原子 CAS）。
 *
 * <p>手机端弱网会导致位置包乱序到达；这里用 {@code SET 新值仅当更大} 的原子脚本挡掉回退包，
 * 数据库唯一索引 {@code (driver_id, seq)} 作为第二道防线。</p>
 */
@Component
public class SeqGuard {

    private static final Logger log = LoggerFactory.getLogger(SeqGuard.class);

    private static final String SCRIPT = """
            local last = tonumber(redis.call('GET', KEYS[1]) or '0')
            local seq = tonumber(ARGV[1])
            if seq <= last then
              return last
            end
            redis.call('SET', KEYS[1], seq, 'EX', ARGV[2])
            return -1
            """;

    private static final DefaultRedisScript<Long> CAS_SCRIPT =
            new DefaultRedisScript<>(SCRIPT, Long.class);

    private final StringRedisTemplate redisTemplate;

    public SeqGuard(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * @return {@code -1} 表示接受；否则返回当前已记录的最大序号（调用方据此提示客户端重置）
     */
    public long tryAdvance(String driverId, long seq, Duration ttl) {
        try {
            Long result = redisTemplate.execute(CAS_SCRIPT, List.of(key(driverId)),
                    String.valueOf(seq), String.valueOf(ttl.toSeconds()));
            return result == null ? -1L : result;
        } catch (RuntimeException ex) {
            log.warn("序号守卫不可用，退化为依赖数据库唯一索引 driver={} error={}", driverId, ex.getMessage());
            return -1L;
        }
    }

    public long lastSeq(String driverId) {
        try {
            String value = redisTemplate.opsForValue().get(key(driverId));
            return value == null ? 0L : Long.parseLong(value);
        } catch (RuntimeException ex) {
            return 0L;
        }
    }

    private String key(String driverId) {
        return "dispatch:seq:" + driverId;
    }
}
