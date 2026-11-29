package com.rh.map.api;

import com.rh.common.api.ApiResponse;
import com.rh.map.api.dto.MapDtos;
import com.rh.map.domain.service.DistrictService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 行政区/城市列表（{@code [补充]} 端点）。
 *
 * <p>代理高德 {@code v3/config/district}，避免前端直连第三方暴露 Key。
 * 结果仅用于展示；是否开城以 pricing-service 的 {@code /api/cities} 为准（IF-03）。</p>
 */
@RestController
@RequestMapping("/api/map")
public class DistrictController {

    private final DistrictService districtService;

    public DistrictController(DistrictService districtService) {
        this.districtService = districtService;
    }

    @GetMapping("/districts")
    public ApiResponse<List<MapDtos.DistrictItem>> districts(
            @RequestParam(required = false) String cityCode,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false, defaultValue = "city") String level) {

        List<MapDtos.DistrictItem> items = districtService.list(cityCode, keyword, level).stream()
                .map(MapDtos.DistrictItem::from)
                .toList();
        return ApiResponse.ok(items);
    }
}
