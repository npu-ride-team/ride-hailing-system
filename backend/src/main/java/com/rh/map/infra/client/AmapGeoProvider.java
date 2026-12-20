package com.rh.map.infra.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.map.config.MapProperties;
import com.rh.map.domain.model.District;
import com.rh.map.domain.model.GeoPoint;
import com.rh.map.domain.model.Place;
import com.rh.map.domain.model.RoutePlan;
import com.rh.map.domain.port.GeoProviderPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 高德地图适配层。
 *
 * <p>关键约束（来自 service-catalog §6.7 与 IF-04）：</p>
 * <ul>
 *   <li>{@code status != 1} 一律视为失败，按能力抛 {@code MAP_UNAVAILABLE} / {@code ROUTE_UNAVAILABLE}；</li>
 *   <li>路线距离/时长缺失或非正数，同样视为失败——<b>绝不返回 0 距离继续下单</b>；</li>
 *   <li>日志只记录接口名与 {@code infocode}，不记录 Key、签名与完整坐标轨迹。</li>
 * </ul>
 */
@Component
public class AmapGeoProvider implements GeoProviderPort {

    private static final Logger log = LoggerFactory.getLogger(AmapGeoProvider.class);

    /**
     * 直辖市的 adcode。高德把北京/上海/天津/重庆标为 province 级、下面直接是 district，
     * 若只按 level=city 过滤，"北京市"不会出现在城市列表里——这是选城市时的经典坑。
     */
    private static final java.util.Set<String> MUNICIPALITIES = java.util.Set.of(
            "110000", "120000", "310000", "500000");

    private final RestClient client;
    private final MapProperties properties;
    private final ObjectMapper objectMapper;

    public AmapGeoProvider(RestClient amapRestClient, MapProperties properties, ObjectMapper objectMapper) {
        this.client = amapRestClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public String providerName() {
        return "AMAP";
    }

    @Override
    public List<District> districts(String cityCode, String keyword, String level) {
        String keywords = firstNonBlank(keyword, cityCode, "中国");
        Map<String, String> params = new LinkedHashMap<>();
        params.put("keywords", keywords);
        params.put("subdistrict", "3");
        params.put("extensions", "base");

        JsonNode root = call("/v3/config/district", params, ErrorCode.MAP_UNAVAILABLE);
        List<District> all = new ArrayList<>();
        for (JsonNode node : root.path("districts")) {
            collectDistrict(node, all);
        }

        List<District> result = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (District district : all) {
            if (!matchesLevel(district, level)) {
                continue;
            }
            if (district.adcode() != null && seen.add(district.adcode())) {
                result.add(district);
            }
        }
        return result;
    }

    private boolean matchesLevel(District district, String level) {
        if (level == null || level.isBlank()) {
            return true;
        }
        if (level.equalsIgnoreCase(district.level())) {
            return true;
        }
        // 查"城市"时把直辖市也算进去（它们在行政区划里是省级）
        return "city".equalsIgnoreCase(level)
                && "province".equalsIgnoreCase(district.level())
                && MUNICIPALITIES.contains(district.adcode());
    }

    private void collectDistrict(JsonNode node, List<District> bucket) {
        String adcode = node.path("adcode").asText(null);
        String name = node.path("name").asText(null);
        String center = node.path("center").asText(null);
        String level = node.path("level").asText(null);
        GeoPoint point = GeoPoint.parse(center);
        if (adcode != null && name != null && point != null) {
            bucket.add(new District(adcode, name, point.lngText(), point.latText(), level));
        }
        JsonNode children = node.path("districts");
        if (children.isArray()) {
            for (JsonNode child : children) {
                collectDistrict(child, bucket);
            }
        }
    }

    @Override
    public List<Place> search(String keyword, String cityCode, GeoPoint near, int limit) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("keywords", keyword);
        params.put("datatype", "all");
        if (cityCode != null && !cityCode.isBlank()) {
            params.put("city", cityCode);
            params.put("citylimit", "true");
        }
        if (near != null) {
            params.put("location", near.toAmap());
        }

        JsonNode root = call("/v3/assistant/inputtips", params, ErrorCode.MAP_UNAVAILABLE);
        List<Place> places = new ArrayList<>();
        JsonNode tips = root.path("tips");
        if (tips.isArray()) {
            for (JsonNode tip : tips) {
                GeoPoint point = GeoPoint.parse(tip.path("location").asText(""));
                String name = tip.path("name").asText(null);
                if (point == null || name == null || name.isBlank()) {
                    // 行政区、公交线路等无坐标的提示项直接丢弃：选不了点就不能下单
                    continue;
                }
                String address = firstNonBlank(tip.path("address").asText(""), tip.path("district").asText(""), "");
                places.add(new Place(name, address, point.lngText(), point.latText(), tip.path("adcode").asText(null)));
                if (places.size() >= limit) {
                    break;
                }
            }
        }
        return places;
    }

    @Override
    public RoutePlan route(GeoPoint origin, GeoPoint dest, String strategy) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("origin", origin.toAmap());
        params.put("destination", dest.toAmap());
        params.put("strategy", strategy == null || strategy.isBlank() ? "0" : strategy);
        params.put("extensions", "base");

        JsonNode root = call("/v3/direction/driving", params, ErrorCode.ROUTE_UNAVAILABLE);
        JsonNode paths = root.path("route").path("paths");
        if (!paths.isArray() || paths.isEmpty()) {
            log.warn("高德未返回可用路线 infocode={}", root.path("infocode").asText());
            throw new BizException(ErrorCode.ROUTE_UNAVAILABLE);
        }

        JsonNode path = paths.get(0);
        int distance = parseInt(path.path("distance").asText("0"));
        int duration = parseInt(path.path("duration").asText("0"));
        if (distance <= 0 || duration <= 0) {
            // 关键防线：0 距离会让计价与订单拿到假数据
            log.warn("高德返回异常里程 distance={} duration={}", distance, duration);
            throw new BizException(ErrorCode.ROUTE_UNAVAILABLE);
        }

        List<GeoPoint> polyline = new ArrayList<>();
        JsonNode steps = path.path("steps");
        if (steps.isArray()) {
            for (JsonNode step : steps) {
                String raw = step.path("polyline").asText("");
                if (raw.isEmpty()) {
                    continue;
                }
                for (String pair : raw.split(";")) {
                    GeoPoint point = GeoPoint.parse(pair);
                    if (point != null) {
                        polyline.add(point);
                    }
                }
            }
        }
        if (polyline.isEmpty()) {
            polyline.add(origin);
            polyline.add(dest);
        }
        return new RoutePlan(distance, duration, polyline, providerName());
    }

    private JsonNode call(String path, Map<String, String> params, ErrorCode failure) {
        MapProperties.Amap amap = properties.getAmap();
        if (!amap.configured()) {
            throw new BizException(failure, "地图服务未配置访问 Key（AMAP_WEB_KEY）");
        }

        Map<String, String> query = new HashMap<>(params);
        query.put("key", amap.getKey());
        String sig = AmapSigner.sign(query, amap.getSignPrivateKey());
        if (sig != null) {
            query.put("sig", sig);
        }

        String body;
        try {
            body = client.get()
                    .uri(uriBuilder -> {
                        uriBuilder.path(path);
                        query.forEach((key, value) -> {
                            if (value != null && !value.isEmpty()) {
                                uriBuilder.queryParam(key, value);
                            }
                        });
                        return uriBuilder.build();
                    })
                    .retrieve()
                    .body(String.class);
        } catch (RestClientException ex) {
            // RestClient 的异常消息可能包含带 key 的请求地址。
            log.warn("调用高德失败 path={} error={}", path, ex.getClass().getSimpleName());
            throw new BizException(failure, "地图服务暂时不可用，请稍后重试");
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (Exception ex) {
            log.warn("高德返回无法解析 path={}", path);
            throw new BizException(failure, "地图服务返回异常，请稍后重试");
        }

        if (!"1".equals(root.path("status").asText())) {
            String info = root.path("info").asText("");
            String infocode = root.path("infocode").asText("");
            log.warn("高德业务失败 path={} info={} infocode={}", path, info, infocode);
            throw new BizException(failure, "地图服务暂时不可用（" + safeInfo(info, infocode) + "）");
        }
        return root;
    }

    private String safeInfo(String info, String infocode) {
        String text = (info == null || info.isBlank()) ? "UNKNOWN" : info;
        return infocode == null || infocode.isBlank() ? text : text + "/" + infocode;
    }

    private int parseInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate;
            }
        }
        return "";
    }
}
