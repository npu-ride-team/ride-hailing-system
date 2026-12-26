package com.rh.map.infra.cache;

import java.time.Duration;
import java.util.Optional;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.rh.common.cache.RedisGate;

import io.micrometer.core.instrument.MeterRegistry;

/** 地图缓存读写失败回源。仅统计实际命中和未命中，不将 Redis 故障算作缓存未命中。 */
@Component
public class CacheStore {
    private final StringRedisTemplate redis;
    private final RedisGate gate;
    private final MeterRegistry metrics;

    public CacheStore(StringRedisTemplate redis, RedisGate gate, MeterRegistry metrics) {
        this.redis = redis;
        this.gate = gate;
        this.metrics = metrics;
    }

    public Optional<String> get(String key) {
        return gate.execute("map.get", () -> {
            String value = redis.opsForValue().get(key);
            metrics.counter("ride.map.cache", "result", value == null ? "miss" : "hit").increment();
            return Optional.ofNullable(value);
        }, Optional.empty());
    }

    public void put(String key, String value, Duration ttl) {
        gate.execute("map.put", () -> {
            redis.opsForValue().set(key, value, ttl);
            return true;
        }, false);
    }
}
