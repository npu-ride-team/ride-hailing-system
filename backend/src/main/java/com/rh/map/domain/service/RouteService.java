package com.rh.map.domain.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.geo.GeoMath;
import com.rh.common.id.Ulid;
import com.rh.map.config.MapProperties;
import com.rh.map.domain.model.GeoPoint;
import com.rh.map.domain.model.RoutePlan;
import com.rh.map.domain.model.RouteRecord;
import com.rh.map.domain.model.RouteView;
import com.rh.map.domain.port.GeoProviderPort;
import com.rh.map.domain.util.PolylineCodec;
import com.rh.map.domain.util.RouteKeyFactory;
import com.rh.map.infra.cache.CacheStore;
import com.rh.map.infra.persistence.RouteCacheRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 路线规划与缓存。
 *
 * <p>三级取数：Redis（10 分钟）→ t_route_cache（7 天）→ 高德。有效期内相同请求复用同一个
 * {@code routeId}，这样"地图展示 / 报价 / 订单"引用的是同一条路线（IF-04）。</p>
 *
 * <p>失败语义：高德不可用一律抛 {@code ROUTE_UNAVAILABLE}（503），<b>绝不降级为 0 距离</b>。</p>
 */
@Service
public class RouteService {

    private static final Logger log = LoggerFactory.getLogger(RouteService.class);
    private static final double MIN_DISTANCE_METERS = 10d;

    private final GeoProviderPort provider;
    private final RouteCacheRepository repository;
    private final CacheStore cache;
    private final ObjectMapper objectMapper;
    private final MapProperties properties;
    private final ConcurrentHashMap<String, CompletableFuture<RouteView>> inFlight = new ConcurrentHashMap<>();

    public RouteService(GeoProviderPort provider, RouteCacheRepository repository, CacheStore cache,
                        ObjectMapper objectMapper, MapProperties properties) {
        this.provider = provider;
        this.repository = repository;
        this.cache = cache;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public RouteView plan(double originLng, double originLat, double destLng, double destLat, String strategy) {
        if (!GeoMath.isValidLngLat(originLng, originLat) || !GeoMath.isValidLngLat(destLng, destLat)) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "originLng",
                    "经纬度不合法，需为 GCJ-02 坐标（经度在前，范围 -180~180 / -90~90）");
        }
        GeoPoint origin = new GeoPoint(GeoMath.round6(originLng), GeoMath.round6(originLat));
        GeoPoint dest = new GeoPoint(GeoMath.round6(destLng), GeoMath.round6(destLat));

        if (GeoMath.distanceMeters(origin.lng(), origin.lat(), dest.lng(), dest.lat()) < MIN_DISTANCE_METERS) {
            throw new BizException(ErrorCode.INVALID_PARAM, "起点与终点过近，请重新选择");
        }

        String routeKey = RouteKeyFactory.key(origin, dest, strategy);
        // 同进程合并正在执行的相同规划，包括 Redis 失效后的回源。失败后移除，允许下次正常重试。
        var task = new CompletableFuture<RouteView>();
        var existing = inFlight.putIfAbsent(routeKey, task);
        if (existing != null) {
            try {
                return existing.join();
            } catch (CompletionException ex) {
                if (ex.getCause() instanceof RuntimeException problem) throw problem;
                throw ex;
            }
        }
        try {
            RouteView result = load(routeKey, origin, dest, strategy);
            task.complete(result);
            return result;
        } catch (RuntimeException | Error ex) {
            task.completeExceptionally(ex);
            throw ex;
        } finally {
            inFlight.remove(routeKey, task);
        }
    }

    private RouteView load(String routeKey, GeoPoint origin, GeoPoint dest, String strategy) {
        String redisKey = "map:route:" + routeKey;

        Optional<RouteView> fromRedis = readCache(redisKey);
        if (fromRedis.isPresent() && fromRedis.get().expiresAt() != null
                && fromRedis.get().expiresAt().isAfter(Instant.now())
                && repository.matchesSnapshot(routeKey, fromRedis.get().routeId(),
                        fromRedis.get().distanceMeters(), fromRedis.get().durationSeconds())) {
            return fromRedis.get();
        }

        Optional<RouteRecord> fromDb = readDatabase(routeKey);
        if (fromDb.isPresent()) {
            RouteRecord record = fromDb.get();
            RouteView view = toView(record, true);
            writeCache(redisKey, view);
            return view;
        }

        RoutePlan plan = provider.route(origin, dest, strategy);
        String polylineJson = PolylineCodec.encode(plan.polyline(),
                properties.getRoute().getMaxPolylinePoints());

        RouteRecord record = new RouteRecord(
                Ulid.newId("rt"),
                routeKey,
                origin.lng(), origin.lat(), dest.lng(), dest.lat(),
                strategy == null ? "0" : strategy,
                plan.distanceMeters(), plan.durationSeconds(),
                polylineJson, plan.provider(),
                Instant.now().plus(Duration.ofSeconds(properties.getRoute().getDbTtlSeconds())));

        String actualRouteId;
        try {
            actualRouteId = repository.upsertAndGetId(record);
        } catch (RuntimeException ex) {
            // 报价和建单都需要读到同一份持久化快照，不能返回无效编号。
            log.warn("路线快照写入失败 routeKey={}", routeKey, ex);
            throw new BizException(ErrorCode.ROUTE_UNAVAILABLE, "路线保存失败，请重新规划");
        }

        if (!record.routeId().equals(actualRouteId)) {
            RouteView winner = byId(actualRouteId);
            writeCache(redisKey, winner);
            return winner;
        }
        RouteView view = new RouteView(actualRouteId, plan.distanceMeters(), plan.durationSeconds(),
                plan.polyline(), false, plan.provider(), record.expiresAt());
        writeCache(redisKey, view);
        return view;
    }

    public RouteView byId(String routeId) {
        Optional<RouteRecord> record = repository.findById(routeId);
        if (record.isEmpty()) {
            throw new BizException(ErrorCode.ROUTE_NOT_FOUND);
        }
        try {
            repository.touch(routeId);
        } catch (RuntimeException ignored) {
            // 计数失败不影响返回
        }
        return toView(record.get(), true);
    }

    private RouteView toView(RouteRecord record, boolean cached) {
        return new RouteView(record.routeId(), record.distanceMeters(), record.durationSeconds(),
                PolylineCodec.decode(record.polylineJson()), cached, record.provider(), record.expiresAt());
    }

    /**
     * 读取持久化缓存。<b>缓存是加速手段，不是真相</b>：数据库异常时降级为直接回源高德，
     * 而不是让整条下单链路的路线规划失败。
     */
    private Optional<RouteRecord> readDatabase(String routeKey) {
        try {
            return repository.findByKey(routeKey);
        } catch (RuntimeException ex) {
            log.warn("路线缓存读取失败，降级回源 routeKey={} error={}", routeKey, ex.getMessage());
            return Optional.empty();
        }
    }

    private Optional<RouteView> readCache(String key) {
        return cache.get(key).flatMap(json -> {
            try {
                RouteView cached = objectMapper.readValue(json, RouteView.class);
                // 缓存里存的是上一次的响应，cached 一定是 false；命中缓存时必须改写为 true，
                // 否则前端看到的 cached 永远是 false，缓存是否生效无法判断。
                return Optional.of(new RouteView(cached.routeId(), cached.distanceMeters(),
                        cached.durationSeconds(), cached.polyline(), true,
                        cached.provider(), cached.expiresAt()));
            } catch (Exception ex) {
                log.warn("路线缓存解析失败，回源 DB key={}", key);
                return Optional.empty();
            }
        });
    }

    private void writeCache(String key, RouteView view) {
        try {
            Duration ttl = Duration.ofSeconds(properties.getCache().getRouteTtlSeconds());
            Duration remaining = Duration.between(Instant.now(), view.expiresAt());
            if (ttl.compareTo(remaining) > 0) ttl = remaining;
            if (ttl.toMillis() > 0) cache.put(key, objectMapper.writeValueAsString(view), ttl);
        } catch (Exception ex) {
            log.warn("路线缓存写入失败 key={}", key);
        }
    }

    /** 供内部（A/D）复用已有路线时使用：不做坐标校验，只按 ID 取。 */
    public List<GeoPoint> polylineOf(String routeId) {
        return byId(routeId).polyline();
    }
}
