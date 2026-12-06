package com.rh.map.api;

import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.map.api.dto.MapDtos;
import com.rh.map.domain.model.GeoPoint;
import com.rh.map.domain.service.AddressService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 地址搜索 / 模糊提示（{@code [补充]} 端点）。
 *
 * <p>无结果返回 200 + 空数组，让前端展示"没有找到相关地点"，而不是报错。</p>
 */
@RestController
@RequestMapping("/api/address")
public class AddressController {

    private final AddressService addressService;

    public AddressController(AddressService addressService) {
        this.addressService = addressService;
    }

    @GetMapping("/search")
    public ApiResponse<List<MapDtos.PlaceItem>> search(
            @RequestParam String keyword,
            @RequestParam(required = false) String cityCode,
            @RequestParam(required = false) Double lng,
            @RequestParam(required = false) Double lat,
            @RequestParam(required = false, defaultValue = "20") int limit) {

        if (keyword == null || keyword.isBlank()) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "keyword", "搜索关键词不能为空");
        }

        GeoPoint near = null;
        if (lng != null && lat != null) {
            if (!com.rh.common.geo.GeoMath.isValidLngLat(lng, lat)) {
                throw BizException.ofField(ErrorCode.INVALID_PARAM, "lng", "当前位置坐标不合法");
            }
            near = new GeoPoint(lng, lat);
        }

        List<MapDtos.PlaceItem> items = addressService.search(keyword.trim(), cityCode, near, limit).stream()
                .map(MapDtos.PlaceItem::from)
                .toList();
        return ApiResponse.ok(items);
    }
}
