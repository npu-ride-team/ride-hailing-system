package com.rh.dispatch.domain.service;

import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.geo.GeoMath;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.event.OutboxService;
import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.model.DriverWorkStatus;
import com.rh.dispatch.domain.model.LocationFix;
import com.rh.dispatch.domain.model.WorkStatus;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import com.rh.dispatch.infra.persistence.LocationRepository;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;
import com.rh.dispatch.infra.redis.DriverGeoIndex;
import com.rh.dispatch.infra.redis.PushThrottle;
import com.rh.dispatch.infra.redis.SeqGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 位置上报（用例 02-004/02-005 的位置依据，IF-09）。
 *
 * <p>三条防线处理弱网乱序：</p>
 * <ol>
 *   <li>采集时间超过阈值 → 丢弃（{@code STALE}）；</li>
 *   <li>Redis 序号 CAS 挡回退包（{@code SEQ_OUT_OF_ORDER}，返回 lastSeq 让客户端重置）；</li>
 *   <li>数据库 {@code (driver_id, seq)} 唯一索引兜底，重复或过期序号不会写入，返回最新序号供客户端恢复。</li>
 * </ol>
 */
@Service
public class LocationService {

    private static final Logger log = LoggerFactory.getLogger(LocationService.class);
    private static final long SEQUENCE_TTL_SECONDS = 3600L;

    public record UploadCommand(String orderId, double lng, double lat, Integer accuracyM,
                                Instant collectedAt, long seq) {
    }

    public record UploadResult(boolean accepted, String reason, long lastSeq) {
    }

    private final LocationRepository locationRepository;
    private final WorkStatusRepository workStatusRepository;
    private final DispatchTaskRepository taskRepository;
    private final SeqGuard seqGuard;
    private final DriverGeoIndex geoIndex;
    private final PushThrottle pushThrottle;
    private final OutboxService outboxService;
    private final DispatchProperties properties;

    public LocationService(LocationRepository locationRepository, WorkStatusRepository workStatusRepository,
                           DispatchTaskRepository taskRepository, SeqGuard seqGuard, DriverGeoIndex geoIndex,
                           PushThrottle pushThrottle, OutboxService outboxService, DispatchProperties properties) {
        this.locationRepository = locationRepository;
        this.workStatusRepository = workStatusRepository;
        this.taskRepository = taskRepository;
        this.seqGuard = seqGuard;
        this.geoIndex = geoIndex;
        this.pushThrottle = pushThrottle;
        this.outboxService = outboxService;
        this.properties = properties;
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public UploadResult upload(String driverId, UploadCommand command) {
        if (!GeoMath.isValidLngLat(command.lng(), command.lat())) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "lng",
                    "坐标不合法，需为 GCJ-02（经度在前，6 位小数）");
        }

        Instant collectedAt = command.collectedAt() == null ? Instant.now() : command.collectedAt();
        long ageSeconds = Duration.between(collectedAt, Instant.now()).getSeconds();
        if (ageSeconds < -30 || ageSeconds > properties.getLocationMaxAgeSeconds()) {
            return new UploadResult(false, "STALE", seqGuard.lastSeq(driverId));
        }

        // 同一司机的定位串行写入。换设备、Redis 失效时仍以持久化序号为下限。
        workStatusRepository.findOrCreate(driverId);
        DriverWorkStatus status = workStatusRepository.lockByDriverId(driverId);
        if (command.orderId() != null && !command.orderId().isBlank()
                && !command.orderId().equals(status.currentOrderId())) {
            throw new BizException(ErrorCode.RESOURCE_NOT_OWNED, "只能为本人当前行程上报轨迹");
        }
        long last = locationRepository.findLastByDriver(driverId).map(LocationFix::seq).orElse(0L);
        if (command.seq() <= last) {
            return new UploadResult(false, "SEQ_OUT_OF_ORDER", Math.max(last, seqGuard.lastSeq(driverId)));
        }
        long guard = seqGuard.tryAdvance(driverId, command.seq(), Duration.ofSeconds(SEQUENCE_TTL_SECONDS));
        if (guard != -1L) {
            // 守卫返回当前最大序号：客户端应使用 lastSeq + 1 继续
            return new UploadResult(false, "SEQ_OUT_OF_ORDER", guard);
        }

        String cityCode = status.hasOperatingCity() ? status.operatingCityCodes().get(0) : null;

        boolean inserted = locationRepository.insert(new LocationFix(
                driverId, command.orderId(), cityCode, command.lng(), command.lat(),
                command.accuracyM(), collectedAt, command.seq()));

        if (!inserted) return new UploadResult(false, "SEQ_OUT_OF_ORDER", command.seq());
        workStatusRepository.updateLastFix(driverId, command.lng(), command.lat(), collectedAt);

        if (status.workStatus() != WorkStatus.OFFLINE) {
            List<String> cities = status.hasOperatingCity() ? status.operatingCityCodes() : List.of();
            cities.forEach(city -> geoIndex.add(city, driverId, command.lng(), command.lat()));
        }

        if (command.orderId() != null && !command.orderId().isBlank()) {
            pushToPassenger(driverId, command.orderId(), command.lng(), command.lat(), collectedAt);
        }

        return new UploadResult(true, null, command.seq());
    }

    /**
     * 把位置推给该订单的乘客（走 outbox，失败由 relay 重试）。
     *
     * <p>乘客 ID 从本地派单任务取，避免每次上报都调用 A 的订单接口（5s 一次 × N 个司机）。
     * 按订单节流，避免 SSE 被位置事件淹没。</p>
     */
    private void pushToPassenger(String driverId, String orderId, double lng, double lat, Instant collectedAt) {
        if (!pushThrottle.acquire(orderId, properties.getLocationPushThrottleMs())) {
            return;
        }
        DispatchTask task = taskRepository.findActiveByOrderId(orderId).orElse(null);
        if (task == null || !driverId.equals(task.driverId()) || task.passengerId() == null) {
            return;
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", orderId);
        payload.put("driverId", driverId);
        payload.put("lng", GeoMath.coord(lng));
        payload.put("lat", GeoMath.coord(lat));
        payload.put("collectedAt", com.rh.common.time.Times.rfc3339(collectedAt));

        outboxService.recordPush("DRIVER_LOCATION", orderId, task.version(),
                List.of(Map.of("userId", task.passengerId(), "role", "PASSENGER")), payload);
        log.debug("位置已入队推送 orderId={} driverId={}", orderId, driverId);
    }
}
