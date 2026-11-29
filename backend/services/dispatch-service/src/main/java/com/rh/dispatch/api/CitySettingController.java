package com.rh.dispatch.api;

import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.dispatch.api.dto.DispatchDtos;
import com.rh.dispatch.api.dto.Requests;
import com.rh.dispatch.domain.service.CitySettingService;
import com.rh.web3.AuthContext;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** 司机设置运营城市（02-011）。 */
@RestController
public class CitySettingController {

    private final CitySettingService citySettingService;

    public CitySettingController(CitySettingService citySettingService) {
        this.citySettingService = citySettingService;
    }

    @PutMapping("/api/city/setting")
    public ApiResponse<Map<String, Object>> set(AuthContext auth,
                                                @Valid @RequestBody Requests.CitySettingRequest request) {
        if (!auth.isDriver()) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅司机账号可设置运营城市");
        }

        CitySettingService.Result result = citySettingService.setOperatingCities(
                auth.userId(), request.cityCodes(), request.expectedVersion());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("effectiveCityCodes", result.effectiveCityCodes());
        data.put("ignored", result.ignored());
        data.put("version", result.status().version());
        data.put("workStatus", result.status().workStatus().name());
        data.put("operatingCityCodes", result.status().operatingCityCodes());
        return ApiResponse.ok(data);
    }
}
