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

        var track = new Summary(Math.max(1, properties.getTrackMaxPoints()));
        locationRepository.visitOrder(orderId, track::append);
        return new TrackView(orderId, track.points, track.meters(), track.seconds(),
                track.points.size() < track.total, track.total);
    }

    /** 内部调用：给 A 做"到达终点/接到乘客"的距离校验与 D 的里程依据。 */
    public Measurement measurement(String orderId) {
        var track = new Summary(0);
        locationRepository.visitOrder(orderId, track::append);
        if (track.total == 0) {
            return new Measurement(false, null, null, null, null, null, 0, null);
        }
        LocationFix first = track.first;
        LocationFix last = track.last;
        return new Measurement(true, track.meters(), track.seconds(),
                new LngLat(first.lng(), first.lat()),
                new LngLat(last.lng(), last.lat()),
                new LngLat(last.lng(), last.lat()),
                track.total, orderId + ":" + track.total + ":" + last.seq());
    }

    /** 完整计算相邻段，只留首末定位和需要显示的样本。 */
    private static final class Summary {
        private final int limit;
        private final List<PointView> points = new ArrayList<>();
        private LocationFix first, last;
        private int total;
        private double distance;

        Summary(int limit) { this.limit = limit; }

        void append(LocationFix fix, int size) {
            if (last == null) first = fix;
            else distance += GeoMath.distanceMeters(last.lng(), last.lat(), fix.lng(), fix.lat());
            last = fix;
            int count = Math.min(size, limit);
            if (count > 0) {
                long next = count == 1 ? size - 1L : points.size() * (size - 1L) / (count - 1);
                if (total == next) points.add(new PointView(GeoMath.coord(fix.lng()), GeoMath.coord(fix.lat()),
                        Times.rfc3339(fix.collectedAt())));
            }
            total++;
        }
        int meters() { return (int) Math.round(distance); }
        int seconds() {
            return total == 0 ? 0 : (int) Times.secondsBetween(first.collectedAt(), last.collectedAt());
        }
    }
}
