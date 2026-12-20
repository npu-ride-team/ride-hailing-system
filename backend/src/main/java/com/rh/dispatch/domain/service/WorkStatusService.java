package com.rh.dispatch.domain.service;

import cn.npu.ride.DriverPresence;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.id.Ulid;
import com.rh.common.time.Times;
import com.rh.dispatch.domain.event.DriverAvailable;
import com.rh.dispatch.domain.model.DriverWorkStatus;
import com.rh.dispatch.domain.model.WorkStatus;
import com.rh.dispatch.domain.port.DriverQualificationPort;
import com.rh.dispatch.domain.port.CityCatalogPort;
import com.rh.dispatch.domain.port.OpenCityView;
import com.rh.dispatch.domain.port.OrderBrief;
import com.rh.dispatch.domain.port.OrderPort;
import com.rh.dispatch.domain.port.QualificationView;
import com.rh.dispatch.infra.persistence.OnlineDurationRepository;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;
import com.rh.dispatch.infra.redis.DriverGeoIndex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 司机工作状态（用例 02-002 开始接单 / 02-007 结束接单）。
 *
 * <p>上线必须同时满足四项校验，任一不满足都不允许进入可接单状态：</p>
 * <ol>
 *   <li>B 的资格为 {@code APPROVED} 且未被禁止运营；</li>
 *   <li>已设置运营城市（且城市为平台已开通）；</li>
 *   <li>没有未完成订单（A 的当前订单为空）；</li>
 *   <li>账号未被禁用。</li>
 * </ol>
 * <p>B/A 不可用时 <b>fail closed</b>：宁可让司机多试一次，也不能让无资格司机上线。</p>
 */
@Service
public class WorkStatusService {

    private static final Logger log = LoggerFactory.getLogger(WorkStatusService.class);

    private final WorkStatusRepository repository;
    private final OnlineDurationRepository durationRepository;
    private final DriverQualificationPort qualificationPort;
    private final OrderPort orderPort;
    private final DriverGeoIndex geoIndex;
    private final CityCatalogPort cityCatalog;
    private final ApplicationEventPublisher events;
    private final DriverPresence presence;

    public WorkStatusService(WorkStatusRepository repository, OnlineDurationRepository durationRepository,
                             DriverQualificationPort qualificationPort, OrderPort orderPort,
                             DriverGeoIndex geoIndex, CityCatalogPort cityCatalog,
                             ApplicationEventPublisher events, DriverPresence presence) {
        this.presence = presence;
        this.repository = repository;
        this.durationRepository = durationRepository;
        this.qualificationPort = qualificationPort;
        this.orderPort = orderPort;
        this.geoIndex = geoIndex;
        this.cityCatalog = cityCatalog;
        this.events = events;
    }

    public DriverWorkStatus get(String driverId) {
        return repository.findOrCreate(driverId)
                .orElseGet(() -> new DriverWorkStatus(driverId, WorkStatus.OFFLINE, null, null,
                        java.util.List.of(), null, null, null, 0L, Instant.now()));
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public DriverWorkStatus goOnline(String driverId, Long expectedVersion) {
        repository.syncAccountOnline(driverId, true);
        DriverWorkStatus current = get(driverId);
        QualificationView qualification = requireApproved(driverId);
        if (!current.hasOperatingCity()) throw new BizException(ErrorCode.CITY_NOT_SET);
        repository.lockCities(current.operatingCityCodes());
        if (current.operatingCityCodes().stream().anyMatch(code ->
                !qualification.permitsCity(code) || !cityCatalog.get(code)
                        .filter(OpenCityView::opened)
                        .filter(city -> city.carTypes().contains(qualification.carType())).isPresent())) {
            throw new BizException(ErrorCode.CITY_NOT_OPEN, "运营城市已停用或与当前车辆、车型不匹配，请重新选择");
        }

        if (current.workStatus() == WorkStatus.ONLINE) {
            return current;
        }
        if (current.workStatus() == WorkStatus.BUSY) {
            throw BizException.withData(ErrorCode.ACTIVE_ORDER_EXISTS,
                    "您有未完成的订单，请先完成后再出车",
                    Map.of("orderId", current.currentOrderId() == null ? "" : current.currentOrderId()));
        }

        Optional<OrderBrief> activeOrder = orderPort.findCurrentByDriver(driverId);
        if (activeOrder.isPresent()) {
            throw new BizException(ErrorCode.ACTIVE_ORDER_EXISTS);
        }

        long version = expectedVersion == null ? current.version() : expectedVersion;
        Instant now = Instant.now();
        int updated = repository.updateStatus(driverId, WorkStatus.OFFLINE, WorkStatus.ONLINE, version, now, null);
        if (updated == 0) {
            throw versionConflict(driverId);
        }

        presence.open(driverId);
        durationRepository.open(driverId, Ulid.newId("os"), now);
        putGeoIndex(driverId, current, qualification);
        events.publishEvent(new DriverAvailable(driverId));
        log.info("司机上线 driverId={} cities={}", driverId, current.operatingCityCodes());
        return get(driverId);
    }

    @Transactional
    public DriverWorkStatus goOffline(String driverId, Long expectedVersion) {
        repository.syncAccountOnline(driverId, false);
        DriverWorkStatus current = get(driverId);

        if (current.workStatus() == WorkStatus.OFFLINE) {
            return current;
        }
        if (current.workStatus() == WorkStatus.BUSY && current.currentOrderId() != null) {
            throw BizException.withData(ErrorCode.ACTIVE_ORDER_EXISTS,
                    "行程进行中，无法收车", Map.of("orderId", current.currentOrderId()));
        }

        long version = expectedVersion == null ? current.version() : expectedVersion;
        int updated = repository.updateStatus(driverId, WorkStatus.ONLINE, WorkStatus.OFFLINE, version, null, null);
        if (updated == 0) {
            throw versionConflict(driverId);
        }

        presence.close(driverId);
        durationRepository.closeOpen(driverId, Instant.now(), "OFFLINE");
        current.operatingCityCodes().forEach(city -> geoIndex.remove(city, driverId));
        log.info("司机收车 driverId={}", driverId);
        return get(driverId);
    }

    /** 派单被 A 确认接单后置 BUSY。 */
    public void markBusy(String driverId, String orderId) {
        if (repository.markBusy(driverId, orderId) == 0) {
            var current = get(driverId);
            if (current.workStatus() != WorkStatus.BUSY || !orderId.equals(current.currentOrderId()))
                throw new BizException(ErrorCode.DRIVER_BUSY, "司机已收车或已有进行中的订单");
        }
    }

    /** 订单结束/取消后释放回 ONLINE。 */
    public void releaseToOnline(String driverId, String orderId) {
        repository.releaseToOnline(driverId, orderId);
    }

    public void syncGeo(String driverId, double lng, double lat) {
        var current = get(driverId);
        current.operatingCityCodes().forEach(city -> geoIndex.add(city, driverId, lng, lat, current.lastFixAt()));
    }

    private void putGeoIndex(String driverId, DriverWorkStatus current, QualificationView qualification) {
        if (current.lastLng() == null || current.lastLat() == null) {
            log.debug("司机上线时无历史定位，等待首次位置上报再入 GEO driverId={}", driverId);
            return;
        }
        current.operatingCityCodes().forEach(city -> {
            if (qualification == null || qualification.operableCityCodes() == null
                    || qualification.operableCityCodes().isEmpty()
                    || qualification.operableCityCodes().contains(city)) {
                geoIndex.add(city, driverId, current.lastLng(), current.lastLat(), current.lastFixAt());
            }
        });
    }

    private QualificationView requireApproved(String driverId) {
        QualificationView qualification = qualificationPort.get(driverId)
                .orElseThrow(() -> new BizException(ErrorCode.DRIVER_NOT_APPROVED,
                        "未查询到资质信息，请先提交证件审核"));
        if (qualification.disabled()) {
            throw new BizException(ErrorCode.DRIVER_DISABLED, "该司机已被禁止运营，请联系管理员");
        }
        if (!qualification.approved()) {
            throw new BizException(ErrorCode.DRIVER_NOT_APPROVED,
                    "当前资质状态为 " + qualification.status() + "，审核通过后才能接单");
        }
        if (!qualification.hasVehicle()) {
            throw new BizException(ErrorCode.DRIVER_NOT_APPROVED, "尚未绑定有效车辆，请联系管理员");
        }
        return qualification;
    }

    private BizException versionConflict(String driverId) {
        DriverWorkStatus latest = get(driverId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("currentStatus", latest.workStatus().name());
        data.put("currentVersion", latest.version());
        return BizException.withData(ErrorCode.VERSION_CONFLICT,
                "工作状态已被其他操作更新，请刷新后重试", data);
    }

    public String latestClosure(String driverId) {
        return durationRepository.latestClosure(driverId);
    }

    public long onlineSecondsToday(String driverId) {
        return onlineSecondsToday(driverId,Instant.now());
    }

    public long onlineSecondsToday(String driverId, Instant now) {
        Instant dayStart = Times.startOfDay(now.atZone(Times.ZONE).toLocalDate());
        return durationRepository.onlineSecondsToday(driverId, dayStart, now);
    }
}
