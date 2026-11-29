package com.rh.map.domain.model;

/** 行政区/城市（仅用于展示；是否可下单以 pricing-service 的开城为准，IF-03）。 */
public record District(String adcode, String name, String centerLng, String centerLat, String level) {
}
