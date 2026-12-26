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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * 候选司机筛选（IF-07 的候选集定义）。
 *
 * <p>条件：{@code workStatus=ONLINE} ∧ 无进行中订单 ∧ 运营城市包含该单城市 ∧ 位置新鲜
 * ∧ B 资格 {@code APPROVED} 且未禁用 ∧ 服务车型匹配。接驾距离仅用于排序和展示。</p>
 *
 * <p>Redis GEO 预查结果必须回数据库复核。候选不足一批时按运营城市和位置新鲜度查全并重排。</p>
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
    boolean lockCandidate(String driverId, String cityCode, String vehicleType) {
        var status = workStatusRepository.tryLockForDispatch(driverId);
        return status != null && eligible(status, cityCode, Instant.now().minusSeconds(properties.getLocationMaxAgeSeconds()))
                && offered(cityCode, vehicleType)
                && qualified(qualificationPort.get(driverId).orElse(null), vehicleType, cityCode);
    }

    Candidate claimed(String driver,double lng,double lat,String vehicleType) {
        var status=workStatusRepository.find(driver).orElseThrow();
        int meters=GeoMath.distanceMetersRounded(lng,lat,status.lastLng(),status.lastLat());
        return new Candidate(driver,meters,vehicleType);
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
        return find(cityCode, pickupLng, pickupLat, vehicleType, Set.of());
    }

    public List<Candidate> find(String cityCode, double pickupLng, double pickupLat, String vehicleType,
                                Set<String> excluded) {
        if (!offered(cityCode, vehicleType)) return List.of();
        Instant freshSince = Instant.now().minusSeconds(properties.getLocationMaxAgeSeconds());
        int limit = properties.getCandidateLimit();
        List<String> geoIds = geoIndex.nearby(cityCode, pickupLng, pickupLat,
                properties.getSearchRadiusMeters(), limit + excluded.size());

        if (geoIds.size() >= limit) {
            var candidates = rank(workStatusRepository.findByDriverIds(geoIds), cityCode, freshSince,
                    pickupLng, pickupLat, vehicleType, excluded);
            if (candidates.size() == limit) {
                count("geo");
                return candidates;
            }
        }

        // 预查范围外、未写入缓存的司机也参与同一排序。
        var online = workStatusRepository.findOnlineByCity(cityCode, freshSince);
        var candidates = rank(online, cityCode, freshSince,
                pickupLng, pickupLat, vehicleType, excluded);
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
                                 double pickupLng, double pickupLat, String vehicleType,
                                 Set<String> excluded) {
        List<Candidate> ranked = new ArrayList<>();
        for (DriverWorkStatus status : statuses) {
            if (excluded.contains(status.driverId()) || !eligible(status, cityCode, freshSince)) continue;
            int distance = GeoMath.distanceMetersRounded(
                    pickupLng, pickupLat, status.lastLng(), status.lastLat());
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
