package com.rh.map.domain.model;

/** 地址搜索结果（POI）。 */
public record Place(String name, String address, String lng, String lat, String adcode) {
}
