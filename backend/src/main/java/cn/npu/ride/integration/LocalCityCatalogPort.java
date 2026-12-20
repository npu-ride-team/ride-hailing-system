package cn.npu.ride.integration;

import com.rh.dispatch.domain.port.CityCatalogPort;
import com.rh.dispatch.domain.port.OpenCityView;
import cn.npu.ride.ServiceAreas;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.Set;

/** 开城与车型：直接读取 D 的城市配置表，不再跨进程调用 pricing-service。 */
@Component
public class LocalCityCatalogPort implements CityCatalogPort {

    private final ServiceAreas areas;

    public LocalCityCatalogPort(ServiceAreas areas) {
        this.areas = areas;
    }

    @Override
    public Optional<OpenCityView> get(String cityCode) {
        return areas.find(cityCode).map(area -> new OpenCityView(
                area.code(), area.name(), area.open(), "unified-v1", Set.copyOf(area.carTypes())));
    }
}
