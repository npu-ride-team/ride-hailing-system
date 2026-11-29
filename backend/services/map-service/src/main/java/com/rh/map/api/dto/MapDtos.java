package com.rh.map.api.dto;

import com.rh.common.time.Times;
import com.rh.map.domain.model.District;
import com.rh.map.domain.model.GeoPoint;
import com.rh.map.domain.model.Place;
import com.rh.map.domain.model.RouteView;

import java.util.ArrayList;
import java.util.List;

/**
 * 对外传输对象。坐标统一 6 位小数<b>字符串</b>；polyline 为 {@code [[lng,lat],...]} 数字数组。
 */
public final class MapDtos {

    private MapDtos() {
    }

    public record DistrictItem(String adcode, String name, String centerLng, String centerLat, String level) {
        public static DistrictItem from(District district) {
            return new DistrictItem(district.adcode(), district.name(),
                    district.centerLng(), district.centerLat(), district.level());
        }
    }

    public record PlaceItem(String name, String address, String lng, String lat, String adcode) {
        public static PlaceItem from(Place place) {
            return new PlaceItem(place.name(), place.address(), place.lng(), place.lat(), place.adcode());
        }
    }

    public record RouteResponse(
            String routeId,
            int distanceMeters,
            int durationSeconds,
            List<List<Double>> polyline,
            boolean cached,
            String provider,
            String expiresAt) {

        public static RouteResponse from(RouteView view) {
            List<List<Double>> points = new ArrayList<>(view.polyline().size());
            for (GeoPoint point : view.polyline()) {
                points.add(List.of(point.lng(), point.lat()));
            }
            return new RouteResponse(view.routeId(), view.distanceMeters(), view.durationSeconds(),
                    points, view.cached(), view.provider(), Times.rfc3339(view.expiresAt()));
        }
    }
}
