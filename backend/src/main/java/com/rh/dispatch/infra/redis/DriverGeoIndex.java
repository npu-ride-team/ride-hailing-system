package com.rh.dispatch.infra.redis;

import com.rh.common.cache.RedisGate;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.model.DriverWorkStatus;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** 按城市维护可重建的位置索引。派单时仍要在数据库中复核位置、资格和司机状态。 */
@Component
public class DriverGeoIndex {
    private final StringRedisTemplate redis;
    private final RedisGate gate;
    private final DispatchProperties properties;

    // 按采集时间防止迟到的提交/补写覆盖新位置，清理批量有上限，避免一次大扫描阻塞 Redis。
    private static final DefaultRedisScript<Long> UPSERT = new DefaultRedisScript<>("""
            local expired = redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', ARGV[1], 'LIMIT', 0, 64)
            if #expired > 0 then
              redis.call('ZREM', KEYS[1], unpack(expired))
              redis.call('ZREM', KEYS[2], unpack(expired))
            end
            local changed = 0
            for i = 3, #ARGV, 4 do
              local driver, stamp = ARGV[i], tonumber(ARGV[i+1])
              local previous = tonumber(redis.call('ZSCORE', KEYS[2], driver) or '0')
              if stamp > tonumber(ARGV[1]) and stamp >= previous then
                redis.call('GEOADD', KEYS[1], ARGV[i+2], ARGV[i+3], driver)
                redis.call('ZADD', KEYS[2], stamp, driver)
                changed = changed + 1
              end
            end
            redis.call('EXPIRE', KEYS[1], ARGV[2])
            redis.call('EXPIRE', KEYS[2], ARGV[2])
            return changed
            """, Long.class);
    private static final DefaultRedisScript<Long> REMOVE = new DefaultRedisScript<>("""
            redis.call('ZREM', KEYS[2], ARGV[1])
            return redis.call('ZREM', KEYS[1], ARGV[1])
            """, Long.class);

    public DriverGeoIndex(StringRedisTemplate redis, RedisGate gate, DispatchProperties properties) {
        this.redis = redis;
        this.gate = gate;
        this.properties = properties;
    }

    private String key(String cityCode) {
        return "geo:drivers:" + cityCode;
    }

    private List<String> keys(String cityCode) {
        String geo = key(cityCode);
        return List.of(geo, "{" + geo + "}:fixes");
    }

    public void add(String cityCode, String driverId, double lng, double lat, Instant fixAt) {
        if (cityCode == null || cityCode.isBlank() || fixAt == null) return;
        update(cityCode, "geo.add", List.of(driverId, Long.toString(fixAt.toEpochMilli()),
                Double.toString(lng), Double.toString(lat)));
    }

    /** 单条 Redis 请求补回当次数据库验出的合格候选，最多 candidate-limit 人。 */
    public void repair(String cityCode, List<DriverWorkStatus> fresh) {
        if (fresh.isEmpty()) return;
        List<String> args = new ArrayList<>();
        for (var driver : fresh) {
            args.add(driver.driverId());
            args.add(Long.toString(driver.lastFixAt().toEpochMilli()));
            args.add(driver.lastLng().toString());
            args.add(driver.lastLat().toString());
        }
        update(cityCode, "geo.repair", args);
    }

    private void update(String cityCode, String operation, List<String> points) {
        RedisGate.afterCommit(() -> gate.execute(operation, () -> {
            int maxAge = properties.getLocationMaxAgeSeconds();
            List<String> args = new ArrayList<>();
            args.add(Long.toString(Instant.now().minusSeconds(maxAge).toEpochMilli()));
            args.add(Long.toString(2L * maxAge));
            args.addAll(points);
            return redis.execute(UPSERT, keys(cityCode), args.toArray());
        }, 0L));
    }

    public void remove(String cityCode, String driverId) {
        if (cityCode == null || cityCode.isBlank()) return;
        RedisGate.afterCommit(() -> gate.execute("geo.remove",
                () -> redis.execute(REMOVE, keys(cityCode), driverId), 0L));
    }

    public List<String> nearby(String cityCode, double lng, double lat, int radiusMeters, int limit) {
        return gate.execute("geo.query", () -> {
            var radius = new Distance(radiusMeters, RedisGeoCommands.DistanceUnit.METERS);
            var circle = new Circle(new Point(lng, lat), radius);
            var options = RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs().sortAscending().limit(limit);
            var result = redis.opsForGeo().radius(key(cityCode), circle, options);
            return result == null ? List.<String>of() :
                    result.getContent().stream().map(item -> item.getContent().getName()).toList();
        }, List.of());
    }
}
