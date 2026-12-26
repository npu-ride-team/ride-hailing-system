package cn.npu.ride;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

import static cn.npu.ride.ApiError.require;

/** 城市总开关、车型开关和不可变价目分开管理。所有写操作先锁定同一城市。 */
@Service
public class CityServiceCatalog {
    private final JdbcTemplate db;
    private final ServiceAreas areas;
    private final PricingService pricing;

    public CityServiceCatalog(JdbcTemplate db, ServiceAreas areas, PricingService pricing) {
        this.db = db;
        this.areas = areas;
        this.pricing = pricing;
    }

    public record Setup(@NotBlank @Pattern(regexp = "[A-Z0-9_]{2,20}") String code,
        @NotBlank @Size(max = 40) String name, @NotNull Boolean enabled, Double lng, Double lat, Integer radius,
        @NotNull @Size(max = 3) List<@NotNull @Valid Price> rules) {
    }

    public record Price(@Pattern(regexp = "[A-Z0-9_]{2,20}") String cityCode,
        @NotBlank @Pattern(regexp = "[A-Z0-9_]{2,20}") String vehicleType,
        @NotNull @DecimalMin("0.01") @DecimalMax("99999") @Digits(integer = 5, fraction = 2) BigDecimal baseAmount,
        @NotNull @DecimalMin("0") @DecimalMax("1000") @Digits(integer = 4, fraction = 2) BigDecimal includedKm,
        @NotNull @DecimalMin("0") @DecimalMax("9999") @Digits(integer = 4, fraction = 2) BigDecimal perKm,
        @NotNull @DecimalMin("0") @DecimalMax("9999") @Digits(integer = 4, fraction = 2) BigDecimal perMinute,
        Boolean enabled) {
    }

    public record Switch(@NotBlank @Pattern(regexp = "[A-Z0-9_]{2,20}") String cityCode, @NotBlank String vehicleType,
        @NotNull Boolean enabled) {
    }

    public record ServicePrice(String vehicleType, boolean enabled, int version, BigDecimal baseAmount,
        BigDecimal includedKm, BigDecimal perKm, BigDecimal perMinute) {
    }

    public record CityView(@JsonUnwrapped ServiceAreas.Area area, List<ServicePrice> services) {
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<CityView> list() {
        // 同时读出各城每个档位的最新版本，避免为列表逐行加载价格历史。
        Map<String, Map<String, ServicePrice>> prices = new HashMap<>();
        db.query("""
            SELECT r.*, p.city_code AS paused FROM fare_rules r
            JOIN (SELECT city_code,vehicle_type,MAX(version) AS latest FROM fare_rules
                  GROUP BY city_code,vehicle_type) l
              ON r.city_code=l.city_code AND r.vehicle_type=l.vehicle_type AND r.version=l.latest
            LEFT JOIN fare_paused_services p ON p.city_code=r.city_code AND p.vehicle_type=r.vehicle_type
            """, (org.springframework.jdbc.core.RowCallbackHandler)row -> {
            String type = row.getString("vehicle_type");
            prices.computeIfAbsent(row.getString("city_code"), key -> new HashMap<>()).put(type,
                new ServicePrice(type, row.getString("paused") == null, row.getInt("version"),
                    row.getBigDecimal("base_amount"), row.getBigDecimal("included_km"), row.getBigDecimal("per_km"),
                    row.getBigDecimal("per_minute")));
        });
        return areas.all().stream().map(area -> {
            var byType = prices.getOrDefault(area.code(), Map.of());
            var services = VehicleTypes.ORDERED.stream()
                .map(type -> byType.getOrDefault(type, new ServicePrice(type, false, 0, null, null, null, null)))
                .toList();
            return new CityView(area, services);
        }).toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ServiceAreas.Area setup(Setup request) {
        String city = request.code();
        areas.createDraft(city, request.name(), request.lng(), request.lat(), request.radius());
        Set<String> seen = new HashSet<>();
        for (var price : request.rules()) {
            require(price.cityCode() == null || city.equals(price.cityCode()), 400, "价格与创建的城市不一致");
            require(seen.add(price.vehicleType()), 400, "同一车型只能填写一次价格");
            publish(city, price);
        }
        if (!request.enabled()) {
            return areas.one(city);
        }
        return areas.save(city, request.name(), true, request.lng(), request.lat(), request.radius(), false);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Object publish(String city, Price price) {
        require(city != null, 400, "请选择城市");
        var rule = pricing.rule(city, price.vehicleType(), price.baseAmount(), price.includedKm(), price.perKm(),
            price.perMinute());
        if (price.enabled() != null) {
            apply(areas.one(city), price.vehicleType(), price.enabled());
        }
        return rule;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ServiceAreas.Area change(Switch request) {
        var city = request.cityCode();
        require(!db.queryForList("SELECT code FROM fare_cities WHERE code=? FOR UPDATE", city).isEmpty(), 404, "城市不存在");
        require(VehicleTypes.ALL.containsKey(request.vehicleType()), 400, "不支持该车型");
        require(!db.queryForList("SELECT id FROM fare_rules WHERE city_code=? AND vehicle_type=? LIMIT 1", city,
            request.vehicleType()).isEmpty(), 409, "请先配置该车型的价格");
        apply(areas.one(city), request.vehicleType(), request.enabled());
        return areas.one(city);
    }

    private void apply(ServiceAreas.Area area, String type, boolean enabled) {
        require(!area.archived(), 409, "城市已归档，请先恢复");
        if (enabled == area.carTypes().contains(type)) {
            return;
        }
        String city = area.code();
        if (enabled) {
            db.update("DELETE FROM fare_paused_services WHERE city_code=? AND vehicle_type=?", city, type);
            return;
        }
        require(!area.enabled() || area.carTypes().size() > 1, 409, "这是最后一种在营服务，请先停用城市");
        require(db.queryForList("""
            SELECT o.id FROM ride_orders o JOIN fare_order_quotes b ON b.order_id=o.id
            JOIN fare_quotes q ON q.id=b.quote_id JOIN fare_rules r ON r.id=q.rule_id
            WHERE r.city_code=? AND r.vehicle_type=? AND o.status NOT IN ('PAID','CANCELLED','REFUNDED')
            LIMIT 1
            """, city, type).isEmpty(), 409, "该车型还有未结束或未结算订单，暂不能停用");
        require(db.queryForList("""
            SELECT e.driver_id FROM t_driver_work_status w
            JOIN driver_eligibility e ON w.driver_id=CONCAT('',e.driver_id)
            JOIN ride_vehicles v ON v.plate_no=e.plate_no AND v.city_code=?
            WHERE w.work_status IN ('ONLINE','BUSY') AND LOCATE(?,w.operating_city_codes)>0
              AND (e.vehicle_type=? OR EXISTS (
                SELECT 1 FROM driver_additional_services a WHERE a.driver_id=e.driver_id
                  AND a.plate_no=e.plate_no AND a.vehicle_type=e.vehicle_type AND a.service_type=?))
            LIMIT 1
            """, city, "\"" + city + "\"", type, type).isEmpty(), 409, "还有可接该车型的司机在线，请先收车");
        db.update("INSERT INTO fare_paused_services(city_code,vehicle_type) VALUES (?,?)", city, type);
    }
}
