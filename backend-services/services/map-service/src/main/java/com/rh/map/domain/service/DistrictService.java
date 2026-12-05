package com.rh.map.domain.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.map.config.MapProperties;
import com.rh.map.domain.model.District;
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
 * 行政区/城市查询。缓存 24 小时：区划数据极少变化，且高德对 district 接口有配额。
 *
 * <p>注意：这里的结果<b>只用于展示与选择</b>；"能否下单"以 pricing-service 的开城配置为准（IF-03）。</p>
 */
@Service
public class DistrictService {

    private static final Logger log = LoggerFactory.getLogger(DistrictService.class);

    private final GeoProviderPort provider;
    private final CacheStore cache;
    private final ObjectMapper objectMapper;
    private final MapProperties properties;

    public DistrictService(GeoProviderPort provider, CacheStore cache, ObjectMapper objectMapper,
                           MapProperties properties) {
        this.provider = provider;
        this.cache = cache;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public List<District> list(String cityCode, String keyword, String level) {
        String cacheKey = "map:district:" + hash(cityCode + "|" + keyword + "|" + level);
        var cached = cache.get(cacheKey);
        if (cached.isPresent()) {
            try {
                return objectMapper.readValue(cached.get(), new TypeReference<List<District>>() {
                });
            } catch (Exception ex) {
                log.warn("区划缓存解析失败，回源高德 key={}", cacheKey);
            }
        }

        List<District> districts = provider.districts(cityCode, keyword, level);
        try {
            cache.put(cacheKey, objectMapper.writeValueAsString(districts),
                    Duration.ofSeconds(properties.getCache().getDistrictTtlSeconds()));
        } catch (Exception ex) {
            log.warn("区划缓存写入失败 key={}", cacheKey);
        }
        return districts;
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
