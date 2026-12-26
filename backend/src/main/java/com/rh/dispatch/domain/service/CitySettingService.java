package com.rh.dispatch.domain.service;

import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.dispatch.domain.model.DriverWorkStatus;
import com.rh.dispatch.domain.model.WorkStatus;
import com.rh.dispatch.domain.port.CityCatalogPort;
import com.rh.dispatch.domain.port.DriverQualificationPort;
import com.rh.dispatch.domain.port.OpenCityView;
import com.rh.dispatch.domain.port.QualificationView;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;
import com.rh.dispatch.infra.redis.DriverGeoIndex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 司机运营城市（用例 02-011）。
 *
 * <p>三个条件求交：<b>平台已开城</b>（D）∩ <b>车辆可运营城市</b>（B）∩ <b>司机勾选</b>。
 * 被拒绝的城市要逐个返回原因，前端才能给出"该城市暂未开通"这类可操作提示。</p>
 */
@Service
public class CitySettingService {

    private static final Logger log = LoggerFactory.getLogger(CitySettingService.class);

    public record IgnoredCity(String cityCode, String reason) {
    }

    public record Result(List<String> effectiveCityCodes, List<IgnoredCity> ignored, DriverWorkStatus status) {
    }

    private final WorkStatusRepository repository;
    private final DriverQualificationPort qualificationPort;
    private final CityCatalogPort cityCatalogPort;
    private final DriverGeoIndex geoIndex;

    public CitySettingService(WorkStatusRepository repository, DriverQualificationPort qualificationPort,
                              CityCatalogPort cityCatalogPort, DriverGeoIndex geoIndex) {
        this.repository = repository;
        this.qualificationPort = qualificationPort;
        this.cityCatalogPort = cityCatalogPort;
        this.geoIndex = geoIndex;
    }

    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Result setOperatingCities(String driverId, List<String> cityCodes, Long expectedVersion) {
        if (cityCodes == null || cityCodes.isEmpty()) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "cityCodes", "请至少选择一个运营城市");
        }

        DriverWorkStatus current = repository.findOrCreate(driverId)
                .orElseThrow(() -> new BizException(ErrorCode.RESOURCE_NOT_FOUND, "司机状态初始化失败"));

        QualificationView qualification = qualificationPort.get(driverId)
                .orElseThrow(() -> new BizException(ErrorCode.DRIVER_NOT_APPROVED, "请先完成资质审核"));

        if (!qualification.approved() || !qualification.hasVehicle()) {
            throw new BizException(ErrorCode.DRIVER_NOT_APPROVED, "请先通过审核并绑定可运营的车辆");
        }
        if (current.workStatus() == WorkStatus.BUSY) {
            throw new BizException(ErrorCode.ACTIVE_ORDER_EXISTS,"行程结束后才可更改运营城市");
        }
        Set<String> accepted = new LinkedHashSet<>();
        List<IgnoredCity> ignored = new ArrayList<>();
        Set<String> requested = new LinkedHashSet<>(cityCodes);

        repository.lockCities(cityCodes);
        for (String cityCode : requested) {
            if (cityCode == null || cityCode.isBlank()) {
                continue;
            }
            Optional<OpenCityView> city = cityCatalogPort.get(cityCode);
            if (city.isEmpty() || !city.get().opened()) {
                ignored.add(new IgnoredCity(cityCode, ErrorCode.CITY_NOT_OPEN.code()));
                continue;
            }
            OpenCityView openCity = city.get();
            if (!qualification.permitsCity(cityCode)) {
                ignored.add(new IgnoredCity(cityCode, "VEHICLE_CITY_UNSUPPORTED"));
                continue;
            }
            if (!qualification.acceptsAny(openCity)) {
                ignored.add(new IgnoredCity(cityCode, "CAR_TYPE_UNSUPPORTED"));
                continue;
            }
            accepted.add(cityCode);
        }

        if (accepted.isEmpty()) {
            String reason = ignored.isEmpty() ? "" : ignored.getFirst().reason();
            String message = switch (reason) {
                case "VEHICLE_CITY_UNSUPPORTED" -> "所选城市与车辆档案不符，请核对车辆的运营城市";
                case "CAR_TYPE_UNSUPPORTED" -> "所选城市没有可接的服务，请核对兼接设置或联系管理员开通对应车型";
                default -> "所选城市尚未开通，请重新选择";
            };
            throw BizException.withData(ErrorCode.CITY_NOT_OPEN, message, Map.of("ignored", ignored));
        }

        long version = expectedVersion == null ? current.version() : expectedVersion;
        List<String> cities = new ArrayList<>(accepted);
        int updated = repository.updateCities(driverId, cities, version);
        if (updated == 0) {
            DriverWorkStatus latest = repository.findOrCreate(driverId).orElse(current);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("currentStatus", latest.workStatus().name());
            data.put("currentVersion", latest.version());
            throw BizException.withData(ErrorCode.VERSION_CONFLICT, "运营城市已被更新，请刷新后重试", data);
        }

        // 已上线的司机切换城市后，GEO 索引必须跟着迁移，否则新城市派不到、老城市还在派
        if (current.workStatus() == WorkStatus.ONLINE && current.lastLng() != null && current.lastLat() != null) {
            current.operatingCityCodes().stream()
                    .filter(old -> !cities.contains(old))
                    .forEach(old -> geoIndex.remove(old, driverId));
            cities.forEach(city -> geoIndex.add(city, driverId, current.lastLng(), current.lastLat(), current.lastFixAt()));
        }

        log.info("设置运营城市 driverId={} accepted={} ignored={}", driverId, cities, ignored);
        return new Result(cities, ignored, repository.findOrCreate(driverId).orElse(current));
    }
}
