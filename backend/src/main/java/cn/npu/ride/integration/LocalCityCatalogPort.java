package cn.npu.ride.integration;

import com.rh.dispatch.domain.port.CityCatalogPort;
import com.rh.dispatch.domain.port.OpenCityView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/** 开城与车型：直接读取 D 的城市配置表，不再跨进程调用 pricing-service。 */
@Component
public class LocalCityCatalogPort implements CityCatalogPort {

    private final JdbcTemplate db;

    public LocalCityCatalogPort(JdbcTemplate db) {
        this.db = db;
    }

    @Override
    public Optional<OpenCityView> get(String cityCode) {
        List<java.util.Map<String, Object>> rows = db.queryForList(
                "SELECT code, name, enabled FROM fare_cities WHERE code=?", cityCode);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        var row = rows.get(0);
        boolean opened = Boolean.TRUE.equals(row.get("enabled"));
        return Optional.of(new OpenCityView(
                String.valueOf(row.get("code")),
                String.valueOf(row.get("name")),
                opened,
                "unified-v1",
                Set.of("ECONOMY", "STANDARD", "PREMIUM")));
    }
}
