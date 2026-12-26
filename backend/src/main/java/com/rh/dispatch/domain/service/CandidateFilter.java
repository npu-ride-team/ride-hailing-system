package com.rh.dispatch.domain.service;

import com.rh.common.geo.GeoMath;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.model.DriverWorkStatus;
import com.rh.dispatch.domain.model.WorkStatus;
import com.rh.dispatch.domain.port.DriverQualificationPort;
import com.rh.dispatch.domain.port.CityCatalogPort;
import com.rh.dispatch.domain.port.QualificationView;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;
import com.rh.dispatch.infra.redis.DriverGeoIndex;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 候选司机筛选（IF-07 的候选集定义）。
 *
 * <p>条件：{@code workStatus=ONLINE} ∧ 无进行中订单 ∧ 运营城市包含该单城市 ∧ 位置新鲜
 * ∧ B 资格 {@code APPROVED} 且未禁用 ∧ 距离在阈值内。按距离升序，取前若干名作为候选。</p>
 *
 * <p>Redis GEO 只做加速：命中后<b>必须回 MySQL 复核</b>，GEO 缺失时退化为全表按城市+位置新鲜度查询，
 * 保证"Redis 挂了也能派单，但绝不派给不该派的司机"。</p>
 */
@Service
public class CandidateFilter {

    private static final Logger log = LoggerFactory.getLogger(CandidateFilter.class);

    public record Candidate(String driverId, int distanceMeters, String carType) {
    }

    private final WorkStatusRepository workStatusRepository;
    private final DriverQualificationPort qualificationPort;
    private final CityCatalogPort cityCatalog;
    private final DriverGeoIndex geoIndex;
    private final DispatchProperties properties;
    private final MeterRegistry metrics;

    public CandidateFilter(WorkStatusRepository workStatusRepository,
                           DriverQualificationPort qualificationPort, DriverGeoIndex geoIndex,
                           DispatchProperties properties, MeterRegistry metrics, CityCatalogPort cityCatalog) {
        this.metrics = metrics;
        this.cityCatalog = cityCatalog;
        this.workStatusRepository = workStatusRepository;
        this.qualificationPort = qualificationPort;
        this.geoIndex = geoIndex;
        this.properties = properties;
    }

    // 不同乘客可能同时命中同一位司机。先锁定该司机再复核可用性及尚未处理的派单。
    boolean lockCandidate(String driverId, String cityCode, double pickupLng, double pickupLat, String vehicleType,
                          int radiusMeters) {
        var status = workStatusRepository.tryLockForDispatch(driverId);
        return status != null && eligible(status, cityCode, Instant.now().minusSeconds(properties.getLocationMaxAgeSeconds()))
                && offered(cityCode, vehicleType)
                && qualified(qualificationPort.get(driverId).orElse(null), vehicleType, cityCode)
                && GeoMath.distanceMetersRounded(pickupLng, pickupLat, status.lastLng(), status.lastLat())
                    <= radiusMeters;
    }

    private boolean qualified(QualificationView qualification, String vehicleType, String cityCode) {
        return qualification != null && qualification.approved() && qualification.hasVehicle()
                && qualification.permitsCity(cityCode)
                && (vehicleType == null || qualification.serviceTypes().contains(vehicleType));
    }

    private boolean offered(String cityCode, String vehicleType) {
        return cityCatalog.get(cityCode).filter(city -> city.opened()
                && (vehicleType == null || city.carTypes().contains(vehicleType))).isPresent();
    }

    private boolean eligible(DriverWorkStatus status, String cityCode, Instant freshSince) {
        return status.workStatus() == WorkStatus.ONLINE && status.currentOrderId() == null
                && status.hasOperatingCity() && status.operatingCityCodes().contains(cityCode)
                && status.lastLng() != null && status.lastLat() != null
                && status.lastFixAt() != null && status.lastFixAt().isAfter(freshSince);
    }

    public List<Candidate> find(String cityCode, double pickupLng, double pickupLat, String vehicleType) {
        return find(cityCode, pickupLng, pickupLat, vehicleType, properties.radiusForRound(1), Set.of());
    }

    public List<Candidate> find(String cityCode, double pickupLng, double pickupLat, String vehicleType,
                                int radiusMeters, Set<String> excluded) {
        if (!offered(cityCode, vehicleType)) return List.of();
        Instant freshSince = Instant.now().minus(properties.getLocationMaxAgeSeconds(), ChronoUnit.SECONDS);
        List<String> geoIds = geoIndex.nearby(cityCode, pickupLng, pickupLat,
                radiusMeters, properties.getCandidateLimit() + excluded.size());

        if (!geoIds.isEmpty()) {
            var candidates = rank(workStatusRepository.findByDriverIds(geoIds), cityCode, freshSince,
                    pickupLng, pickupLat, vehicleType, radiusMeters, excluded);
            if (!candidates.isEmpty()) {
                count("geo");
                return candidates;
            }
        }

        // 缓存可能只命中已拒司机或错误车型，继续用数据库中的可用司机补查。
        var online = workStatusRepository.findOnlineByCity(cityCode, freshSince);
        var candidates = rank(online, cityCode, freshSince,
                pickupLng, pickupLat, vehicleType, radiusMeters, excluded);
        if (!candidates.isEmpty()) {
            var ids = new java.util.HashSet<String>();
            candidates.forEach(candidate -> ids.add(candidate.driverId()));
            geoIndex.repair(cityCode, online.stream().filter(driver -> ids.contains(driver.driverId())).toList());
        }
        count(candidates.isEmpty() ? "none" : "database");
        return candidates;
    }

    private void count(String source) {
        metrics.counter("ride.dispatch.candidates", "source", source).increment();
    }

    private List<Candidate> rank(List<DriverWorkStatus> statuses, String cityCode, Instant freshSince,
                                 double pickupLng, double pickupLat, String vehicleType, int radiusMeters,
                                 Set<String> excluded) {
        List<Candidate> ranked = new ArrayList<>();
        for (DriverWorkStatus status : statuses) {
            if (excluded.contains(status.driverId()) || !eligible(status, cityCode, freshSince)) continue;
            int distance = GeoMath.distanceMetersRounded(
                    pickupLng, pickupLat, status.lastLng(), status.lastLat());
            if (distance > radiusMeters) {
                continue;
            }
            ranked.add(new Candidate(status.driverId(), distance, null));
        }
        ranked.sort(Comparator.comparingInt(Candidate::distanceMeters).thenComparing(Candidate::driverId));

        List<Candidate> approved = new ArrayList<>();
        for (Candidate candidate : ranked) {
            QualificationView qualification = qualificationPort.get(candidate.driverId()).orElse(null);
            if (!qualified(qualification, vehicleType, cityCode)) {
                log.info("候选司机资格不满足，跳过 driverId={}", candidate.driverId());
                continue;
            }
            approved.add(new Candidate(candidate.driverId(), candidate.distanceMeters(),
                    qualification.carType()));
            if (approved.size() >= properties.getCandidateLimit()) {
                break;
            }
        }
        return approved;
    }
}
