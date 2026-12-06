package com.rh.dispatch.domain.model;

/** 经纬度（GCJ-02，经度在前），仅服务内部使用。 */
public record LngLat(double lng, double lat) {

    public String lngText() {
        return com.rh.common.geo.GeoMath.coord(lng);
    }

    public String latText() {
        return com.rh.common.geo.GeoMath.coord(lat);
    }
}
