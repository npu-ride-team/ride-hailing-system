package com.rh.dispatch.domain.service;

import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.geo.GeoMath;
import com.rh.common.time.Times;
import com.rh.dispatch.config.DispatchProperties;
import com.rh.dispatch.domain.model.LngLat;
import com.rh.dispatch.domain.model.LocationFix;
import com.rh.dispatch.domain.port.OrderBrief;
import com.rh.dispatch.domain.port.OrderPort;
import com.rh.dispatch.infra.persistence.LocationRepository;
import com.rh.web3.AuthContext;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 轨迹查询与行程测量摘要（IF-09 提供方）。
 *
 * <p>越权防护：<b>只有该订单的乘客、司机或管理员</b>能看轨迹；事件不是越权读取订单的入口。</p>
 */
@Service
public class TrackService {

    public record PointView(String lng, String lat, String collectedAt) {
    }

    public record TrackView(String orderId, List<PointView> points, int distanceMeters, int durationSeconds,
                            boolean sampled, int totalPoints) {
    }

    public record Measurement(boolean available, Integer distanceMeters, Integer durationSeconds,
                              LngLat startPoint, LngLat endPoint, LngLat lastPoint,
                              int pointCount, String measurementRef) {
    }

    private final LocationRepository locationRepository;
    private final OrderPort orderPort;
    private final DispatchProperties properties;

    public TrackService(LocationRepository locationRepository, OrderPort orderPort,
                        DispatchProperties properties) {
        this.locationRepository = locationRepository;
        this.orderPort = orderPort;
        this.properties = properties;
    }

    public TrackView track(AuthContext auth, String orderId) {
        OrderBrief order = orderPort.findById(orderId)
                .orElseThrow(() -> new BizException(ErrorCode.ORDER_NOT_FOUND));

        boolean owned = order.passengerId() != null && order.passengerId().equals(auth.userId())
                || order.driverId() != null && order.driverId().equals(auth.userId());
        if (!owned && !auth.isAdmin()) {
            throw new BizException(ErrorCode.SUBSCRIBE_FORBIDDEN);
        }

        List<LocationFix> fixes = locationRepository.findByOrder(orderId, 5000);
        return build(orderId, fixes);
    }

    /** 内部调用：给 A 做"到达终点/接到乘客"的距离校验与 D 的里程依据。 */
    public Measurement measurement(String orderId) {
        List<LocationFix> fixes = locationRepository.findByOrder(orderId, 5000);
        if (fixes.isEmpty()) {
            return new Measurement(false, null, null, null, null, null, 0, null);
        }
        GeoSummary summary = summarize(fixes);
        LocationFix first = fixes.get(0);
        LocationFix last = fixes.get(fixes.size() - 1);
        return new Measurement(true, summary.distanceMeters(), summary.durationSeconds(),
                new LngLat(first.lng(), first.lat()),
                new LngLat(last.lng(), last.lat()),
                new LngLat(last.lng(), last.lat()),
                fixes.size(), orderId + ":" + fixes.size() + ":" + last.seq());
    }

    private TrackView build(String orderId, List<LocationFix> fixes) {
        GeoSummary summary = summarize(fixes);
        int maxPoints = properties.getTrackMaxPoints();
        List<PointView> points = new ArrayList<>();
        boolean sampled = fixes.size() > maxPoints;
        if (!sampled) {
            for (LocationFix fix : fixes) {
                points.add(new PointView(GeoMath.coord(fix.lng()), GeoMath.coord(fix.lat()),
                        Times.rfc3339(fix.collectedAt())));
            }
        } else {
            int step = (int) Math.ceil(fixes.size() / (double) maxPoints);
            for (int i = 0; i < fixes.size(); i += step) {
                LocationFix fix = fixes.get(i);
                points.add(new PointView(GeoMath.coord(fix.lng()), GeoMath.coord(fix.lat()),
                        Times.rfc3339(fix.collectedAt())));
            }
        }
        return new TrackView(orderId, points, summary.distanceMeters(), summary.durationSeconds(),
                sampled, fixes.size());
    }

    private GeoSummary summarize(List<LocationFix> fixes) {
        if (fixes.isEmpty()) {
            return new GeoSummary(0, 0);
        }
        double distance = 0d;
        for (int i = 1; i < fixes.size(); i++) {
            LocationFix prev = fixes.get(i - 1);
            LocationFix curr = fixes.get(i);
            distance += GeoMath.distanceMeters(prev.lng(), prev.lat(), curr.lng(), curr.lat());
        }
        Instant start = fixes.get(0).collectedAt();
        Instant end = fixes.get(fixes.size() - 1).collectedAt();
        return new GeoSummary((int) Math.round(distance), (int) Times.secondsBetween(start, end));
    }

    private record GeoSummary(int distanceMeters, int durationSeconds) {
    }
}
