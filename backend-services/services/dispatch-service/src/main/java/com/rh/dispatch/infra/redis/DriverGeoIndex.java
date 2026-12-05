package com.rh.dispatch.infra.redis;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.GeoOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 司机地理位置索引（Redis GEO，按运营城市分桶）。
 *
 * <p>定位：<b>只是索引，不是真相</b>。命中后必须回 MySQL 复核工作状态、城市与资格，
 * 避免"Redis 里还有、实际已收车"的脏数据把单派给下线司机（service-catalog 的风险项）。</p>
 */
@Component
public class DriverGeoIndex {

    private static final Logger log = LoggerFactory.getLogger(DriverGeoIndex.class);

    private final StringRedisTemplate redisTemplate;

    public DriverGeoIndex(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    private String key(String cityCode) {
        return "geo:drivers:" + cityCode;
    }

    public void add(String cityCode, String driverId, double lng, double lat) {
        if (cityCode == null || cityCode.isBlank()) {
            return;
        }
        try {
            geo().add(key(cityCode), new Point(lng, lat), driverId);
        } catch (RuntimeException ex) {
            log.warn("写入司机 GEO 失败 city={} driver={} error={}", cityCode, driverId, ex.getMessage());
        }
    }

    public void remove(String cityCode, String driverId) {
        if (cityCode == null || cityCode.isBlank()) {
            return;
        }
        try {
            geo().remove(key(cityCode), driverId);
        } catch (RuntimeException ex) {
            log.warn("移除司机 GEO 失败 city={} driver={} error={}", cityCode, driverId, ex.getMessage());
        }
    }

    /** 返回按距离升序的司机 ID 列表（已剔除自身之外无关成员由调用方处理）。 */
    public List<String> nearby(String cityCode, double lng, double lat, int radiusMeters, int limit) {
        List<String> drivers = new ArrayList<>();
        try {
            Circle circle = new Circle(new Point(lng, lat),
                    new Distance(radiusMeters, RedisGeoCommands.DistanceUnit.METERS));
            GeoResults<RedisGeoCommands.GeoLocation<String>> results = geo().radius(
                    key(cityCode), circle,
                    RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs()
                            .includeDistance()
                            .sortAscending()
                            .limit(limit));
            if (results != null) {
                results.forEach(result -> drivers.add(result.getContent().getName()));
            }
        } catch (RuntimeException ex) {
            log.warn("查询司机 GEO 失败 city={} error={}", cityCode, ex.getMessage());
        }
        return drivers;
    }

    private GeoOperations<String, String> geo() {
        return redisTemplate.opsForGeo();
    }
}
