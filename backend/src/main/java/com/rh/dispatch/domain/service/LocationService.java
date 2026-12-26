package com.rh.dispatch.domain.service;

import cn.npu.ride.DriverPresence;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.geo.GeoMath;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.event.DriverAvailable;
import com.rh.dispatch.domain.event.OutboxService;
import com.rh.dispatch.domain.model.DispatchTask;
import com.rh.dispatch.domain.model.DriverWorkStatus;
import com.rh.dispatch.domain.model.LocationFix;
import com.rh.dispatch.domain.model.TaskStatus;
import com.rh.dispatch.domain.model.WorkStatus;
import com.rh.dispatch.infra.persistence.DispatchTaskRepository;
import com.rh.dispatch.infra.persistence.LocationLeaseRepository;
import com.rh.dispatch.infra.persistence.LocationLeaseRepository.Reporter;
import com.rh.dispatch.infra.persistence.LocationRepository;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;
import com.rh.dispatch.infra.redis.DriverGeoIndex;
import com.rh.dispatch.infra.redis.PushThrottle;
import com.rh.dispatch.infra.redis.SeqGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 位置上报（用例 02-004/02-005 的位置依据，IF-09）。
 *
 * <p>三条防线处理弱网乱序：</p>
 * <ol>
 *   <li>采集时间超过阈值 → 丢弃（{@code STALE}）；</li>
 *   <li>司机行锁及数据库 {@code (driver_id, seq)} 唯一索引拦截重复和回退序号；</li>
 *   <li>提交后推进 Redis 序号提示与位置索引，避免事务回滚导致合法重试被误拒。</li>
 * </ol>
 */
@Service
public class LocationService {

    private static final Logger log = LoggerFactory.getLogger(LocationService.class);
    private static final long SEQUENCE_TTL_SECONDS = 3600L;

    public record UploadCommand(String orderId, double lng, double lat, Integer accuracyM,
                                Instant collectedAt, long seq, String sessionRef, String source,
                                String reporterId, boolean takeover) {
        public UploadCommand(String orderId, double lng, double lat, Integer accuracyM,
                             Instant collectedAt, long seq) {
            this(orderId, lng, lat, accuracyM, collectedAt, seq, null, null, null, false);
        }
    }

    public record UploadResult(boolean accepted, String reason, long lastSeq, boolean onTrip) {
        public UploadResult(boolean accepted, String reason, long lastSeq) {
            this(accepted, reason, lastSeq, false);
        }
    }

    private final LocationRepository locationRepository;
    private final LocationLeaseRepository leases;
    private final WorkStatusRepository workStatusRepository;
    private final DispatchTaskRepository taskRepository;
    private final SeqGuard seqGuard;
    private final DriverGeoIndex geoIndex;
    private final PushThrottle pushThrottle;
    private final OutboxService outboxService;
    private final DispatchProperties properties;
    private final ApplicationEventPublisher events;
    private final DriverPresence presence;

    public LocationService(LocationRepository locationRepository, WorkStatusRepository workStatusRepository,
                           DispatchTaskRepository taskRepository, SeqGuard seqGuard, DriverGeoIndex geoIndex,
                           PushThrottle pushThrottle, OutboxService outboxService, DispatchProperties properties,
                           ApplicationEventPublisher events, DriverPresence presence, LocationLeaseRepository leases) {
        this.leases = leases;
        this.presence = presence;
        this.locationRepository = locationRepository;
        this.workStatusRepository = workStatusRepository;
        this.taskRepository = taskRepository;
        this.seqGuard = seqGuard;
        this.geoIndex = geoIndex;
        this.pushThrottle = pushThrottle;
        this.outboxService = outboxService;
        this.properties = properties;
        this.events = events;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public UploadResult upload(String driverId, UploadCommand command) {
        if (!GeoMath.isValidLngLat(command.lng(), command.lat())) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "lng",
                    "坐标不合法，需为 GCJ-02（经度在前，6 位小数）");
        }

        Instant now = Instant.now();
        Instant rawTime = command.collectedAt() == null ? now : command.collectedAt();
        long ageSeconds = Duration.between(rawTime, now).getSeconds();
        if (ageSeconds > properties.getLocationMaxAgeSeconds() || ageSeconds < -5) {
            return new UploadResult(false, "STALE", seqGuard.lastSeq(driverId));
        }

        // DATETIME(3)可能向上舍入。同一毫秒内按序号排序，避免后到的点被误判为过期。
        Instant collectedAt = rawTime.truncatedTo(ChronoUnit.MILLIS);
        workStatusRepository.findOrCreate(driverId);
        DriverWorkStatus status = workStatusRepository.lock(driverId);
        if (command.orderId() != null && !command.orderId().isBlank()
                && (status.workStatus() != WorkStatus.BUSY || !command.orderId().equals(status.currentOrderId()))) {
            throw new BizException(ErrorCode.RESOURCE_NOT_OWNED, "只能上报当前承接订单的位置");
        }
        // 旧客户端可省略来源，但不能越过其他窗口仍有效的租期。
        String orderId = status.workStatus() == WorkStatus.BUSY ? status.currentOrderId() : null;
        if ((command.source() == null) != (command.reporterId() == null)
                || (command.takeover() && command.reporterId() == null)
                || (("SIMULATION".equals(command.source()) || (command.takeover() && orderId != null))
                    && (orderId == null || !orderId.equals(command.orderId())))) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "source", "请核对定位来源和当前订单");
        }
        Reporter reporter = command.reporterId() == null ? null : new Reporter(
                command.sessionRef() == null ? "" : command.sessionRef(), command.reporterId(), command.source());
        // 以司机行锁串行检查上报，即使 Redis 不可用也不能用重放或迟到的坐标覆盖当前位置。
        var previous = locationRepository.findLastByDriver(driverId).orElse(null);
        if (!LocationFix.usable(command.accuracyM())) {
            return new UploadResult(false, "INACCURATE", previous == null ? 0L : previous.seq());
        }
        if (!command.takeover() && leases.occupied(driverId, orderId, reporter)) {
            return new UploadResult(false, "SOURCE_IN_USE", previous == null ? 0L : previous.seq());
        }
        if (previous != null && command.seq() <= previous.seq()) {
            return new UploadResult(false, "SEQ_OUT_OF_ORDER", previous.seq());
        }
        if (previous != null && collectedAt.isBefore(previous.collectedAt())) {
            return new UploadResult(false, "STALE", previous.seq());
        }

        String cityCode = status.hasOperatingCity() ? status.operatingCityCodes().get(0) : null;

        boolean inserted = locationRepository.insert(new LocationFix(
                driverId, orderId, cityCode, command.lng(), command.lat(),
                command.accuracyM(), collectedAt, command.seq()));

        if (!inserted) return new UploadResult(false, "SEQ_OUT_OF_ORDER", command.seq());
        if (reporter != null) leases.renew(driverId, orderId, reporter);
        workStatusRepository.updateLastFix(driverId, command.lng(), command.lat(), collectedAt);
        seqGuard.remember(driverId, command.seq(), Duration.ofSeconds(SEQUENCE_TTL_SECONDS));
        if (status.workStatus() != WorkStatus.OFFLINE) presence.heartbeat(driverId);

        if (status.workStatus() != WorkStatus.OFFLINE) {
            List<String> cities = status.hasOperatingCity() ? status.operatingCityCodes() : List.of();
            cities.forEach(city -> geoIndex.add(city, driverId, command.lng(), command.lat(), collectedAt));
        }

        if (orderId != null) {
            pushToPassenger(driverId, orderId, command.lng(), command.lat(), collectedAt);
        } else if (status.workStatus() == WorkStatus.ONLINE && status.currentOrderId() == null) {
            events.publishEvent(new DriverAvailable(driverId));
        }

        return new UploadResult(true, null, command.seq(), orderId != null);
    }

    /**
     * 把位置推给该订单的乘客（走 outbox，失败由 relay 重试）。
     *
     * <p>乘客 ID 从本地派单任务取，避免每次上报都调用 A 的订单接口（5s 一次 × N 个司机）。
     * 按订单节流，避免 SSE 被位置事件淹没。</p>
     */
    private void pushToPassenger(String driverId, String orderId, double lng, double lat, Instant collectedAt) {
        DispatchTask task = taskRepository.findActiveByOrderId(orderId).orElse(null);
        if (task == null || task.status() != TaskStatus.ACCEPTED || !driverId.equals(task.driverId())
                || task.passengerId() == null || !pushThrottle.acquire(orderId, properties.getLocationPushThrottleMs())) {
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
