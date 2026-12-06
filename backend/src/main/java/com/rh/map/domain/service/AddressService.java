package com.rh.map.domain.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.map.config.MapProperties;
import com.rh.map.domain.model.GeoPoint;
import com.rh.map.domain.model.Place;
import com.rh.map.domain.port.GeoProviderPort;
import com.rh.map.infra.cache.CacheStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;

/**
 * 地址搜索。缓存 5 分钟：搜索词命中率有限，但短时间内重复输入很常见；
 * 空结果也缓存，避免对高德反复打无效请求。
 */
@Service
public class AddressService {

    private static final Logger log = LoggerFactory.getLogger(AddressService.class);

    private final GeoProviderPort provider;
    private final CacheStore cache;
    private final ObjectMapper objectMapper;
    private final MapProperties properties;

    public AddressService(GeoProviderPort provider, CacheStore cache, ObjectMapper objectMapper,
                          MapProperties properties) {
        this.provider = provider;
        this.cache = cache;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public List<Place> search(String keyword, String cityCode, GeoPoint near, int limit) {
        int safeLimit = limit <= 0 ? 20 : Math.min(limit, 50);
        String cacheKey = "map:poi:" + hash(keyword + "|" + cityCode + "|" + near + "|" + safeLimit);

        var cached = cache.get(cacheKey);
        if (cached.isPresent()) {
            try {
                return objectMapper.readValue(cached.get(), new TypeReference<List<Place>>() {
                });
            } catch (Exception ex) {
                log.warn("地址缓存解析失败，回源高德");
            }
        }

        List<Place> places = provider.search(keyword, cityCode, near, safeLimit);
        try {
            cache.put(cacheKey, objectMapper.writeValueAsString(places),
                    Duration.ofSeconds(properties.getCache().getSearchTtlSeconds()));
        } catch (Exception ex) {
            log.warn("地址缓存写入失败");
        }
        return places;
    }

    private String hash(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sb.append(Character.forDigit((bytes[i] >> 4) & 0xF, 16));
                sb.append(Character.forDigit(bytes[i] & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception ex) {
            return Integer.toHexString(text.hashCode());
        }
    }
}
