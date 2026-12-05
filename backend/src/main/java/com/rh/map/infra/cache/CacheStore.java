package com.rh.map.infra.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * Redis 缓存薄封装。
 *
 * <p>刻意做成"缓存失败不影响主流程"：Redis 抖动时退化为直接打 DB / 高德，
 * 而不是让整个地图服务不可用（地图是下单链路上的关键依赖，不能用缓存把链路拖死）。</p>
 */
@Component
public class CacheStore {

    private static final Logger log = LoggerFactory.getLogger(CacheStore.class);

    private final StringRedisTemplate redisTemplate;

    public CacheStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public Optional<String> get(String key) {
        try {
            return Optional.ofNullable(redisTemplate.opsForValue().get(key));
        } catch (RuntimeException ex) {
            log.warn("读取缓存失败 key={} error={}", key, ex.getMessage());
            return Optional.empty();
        }
    }

    public void put(String key, String value, Duration ttl) {
        try {
            redisTemplate.opsForValue().set(key, value, ttl);
        } catch (RuntimeException ex) {
            log.warn("写入缓存失败 key={} error={}", key, ex.getMessage());
        }
    }
}
