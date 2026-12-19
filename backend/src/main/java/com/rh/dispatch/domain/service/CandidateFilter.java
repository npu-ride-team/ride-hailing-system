package com.rh.dispatch.domain.service;

import com.rh.common.geo.GeoMath;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.model.DriverWorkStatus;
import com.rh.dispatch.domain.model.WorkStatus;
import com.rh.dispatch.domain.port.DriverQualificationPort;
import com.rh.dispatch.domain.port.QualificationView;
import com.rh.dispatch.infra.persistence.WorkStatusRepository;
import com.rh.dispatch.infra.redis.DriverGeoIndex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    private final DriverGeoIndex geoIndex;
    private final DispatchProperties properties;

    public CandidateFilter(WorkStatusRepository workStatusRepository,
                           DriverQualificationPort qualificationPort, DriverGeoIndex geoIndex,
                           DispatchProperties properties) {
        this.workStatusRepository = workStatusRepository;
        this.qualificationPort = qualificationPort;
        this.geoIndex = geoIndex;
        this.properties = properties;
    }

    public List<Candidate> find(String cityCode, double pickupLng, double pickupLat) {
        return find(cityCode, pickupLng, pickupLat, properties.radiusForRound(1), Set.of());
    }

    /**
     * 按指定半径筛选候选，并排除本轮不应再派到的司机（已拒/超时）。
     */
    public List<Candidate> find(String cityCode, double pickupLng, double pickupLat,
                                int radiusMeters, Set<String> excludedDriverIds) {
        Instant freshSince = Instant.now().minus(properties.getLocationMaxAgeSeconds() * 5L, ChronoUnit.SECONDS);
        Set<String> excluded = excludedDriverIds == null ? Set.of() : excludedDriverIds;
        int limit = properties.getCandidateLimit() + excluded.size();

        Map<String, DriverWorkStatus> statusById = new LinkedHashMap<>();
        List<String> geoIds = geoIndex.nearby(cityCode, pickupLng, pickupLat, radiusMeters, limit);

        if (!geoIds.isEmpty()) {
            workStatusRepository.findByDriverIds(geoIds)
                    .forEach(status -> statusById.put(status.driverId(), status));
        }

        if (statusById.isEmpty()) {
            log.info("GEO 未命中或不可用，退化为 MySQL 按城市筛选 city={}", cityCode);
            workStatusRepository.findOnlineByCity(cityCode, freshSince)
                    .forEach(status -> statusById.put(status.driverId(), status));
        }

        List<DriverWorkStatus> eligible = statusById.values().stream()
                .filter(status -> !excluded.contains(status.driverId()))
                .filter(status -> status.workStatus() == WorkStatus.ONLINE)
                .filter(status -> status.currentOrderId() == null)
                .filter(status -> status.hasOperatingCity() && status.operatingCityCodes().contains(cityCode))
                .filter(status -> status.lastLng() != null && status.lastLat() != null)
                .filter(status -> status.lastFixAt() != null && status.lastFixAt().isAfter(freshSince))
                .toList();

        List<Candidate> ranked = new ArrayList<>(eligible.size());
        for (DriverWorkStatus status : eligible) {
            int distance = GeoMath.distanceMetersRounded(
                    pickupLng, pickupLat, status.lastLng(), status.lastLat());
            if (distance > radiusMeters) {
                continue;
            }
            ranked.add(new Candidate(status.driverId(), distance, null));
        }
        ranked.sort(Comparator.comparingInt(Candidate::distanceMeters));

        List<Candidate> approved = new ArrayList<>();
        for (Candidate candidate : ranked) {
            QualificationView qualification = qualificationPort.get(candidate.driverId()).orElse(null);
            if (qualification == null || !qualification.approved() || !qualification.hasVehicle()) {
                log.info("候选司机资格不满足，跳过 driverId={}", candidate.driverId());
                continue;
            }
            approved.add(new Candidate(candidate.driverId(), candidate.distanceMeters(),
                    qualification.carType()));
            if (approved.size() >= 3) {
                break;
            }
        }
        return approved;
    }
}
