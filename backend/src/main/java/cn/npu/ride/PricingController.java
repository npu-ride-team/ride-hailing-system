package cn.npu.ride;

import java.math.BigDecimal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.ride.AuthService.role;

@RestController
@RequestMapping("/api/pricing")
public class PricingController {
    private final AuthService auth;
    private final PricingService pricing;
    private final ServiceAreas areas;
    private final CityServiceCatalog catalog;

    public PricingController(AuthService auth, PricingService pricing, ServiceAreas areas, CityServiceCatalog catalog) {
        this.auth = auth;
        this.pricing = pricing;
        this.areas = areas;
        this.catalog = catalog;
    }

    public record City(@NotBlank @Pattern(regexp = "[A-Z0-9_]{2,20}") String code,
        @NotBlank @Size(max = 40) String name, @NotNull Boolean enabled, Double lng, Double lat, Integer radius,
        boolean archived) {
    }

    public record Preview(@Valid @NotNull CityServiceCatalog.Price rule,
        @NotNull @DecimalMin("0.1") @DecimalMax("200") BigDecimal distanceKm,
        @NotNull @DecimalMin("0") @DecimalMax("10080") BigDecimal minutes) {
    }

    @GetMapping("/cities")
    public Object cities(@RequestHeader(value = "Authorization", required = false) String a) {
        return auth.user(a).role().equals("ADMIN") ? catalog.list() : pricing.cities(false);
    }

    @GetMapping("/vehicles")
    public Object vehicles(@RequestHeader(value = "Authorization", required = false) String a) {
        auth.user(a);
        return VehicleTypes.ALL;
    }

    @PostMapping("/cities")
    public Object city(@RequestHeader(value = "Authorization", required = false) String a, @Valid @RequestBody City r) {
        role(auth.user(a), "ADMIN");
        return areas.save(r.code(), r.name(), r.enabled(), r.lng(), r.lat(), r.radius(), r.archived());
    }

    @PostMapping("/cities/setup")
    public Object setup(@RequestHeader(value = "Authorization", required = false) String a,
        @Valid @RequestBody CityServiceCatalog.Setup request) {
        role(auth.user(a), "ADMIN");
        return catalog.setup(request);
    }

    @PutMapping("/services")
    public Object change(@RequestHeader(value = "Authorization", required = false) String a,
        @Valid @RequestBody CityServiceCatalog.Switch request) {
        role(auth.user(a), "ADMIN");
        return catalog.change(request);
    }

    @GetMapping("/rules")
    public Object rules(@RequestHeader(value = "Authorization", required = false) String a,
        @RequestParam String cityCode) {
        boolean admin = "ADMIN".equals(auth.user(a).role());
        if (admin) {
            return pricing.rules(cityCode);
        }
        var city = areas.one(cityCode);
        ApiError.require(city.open(), 409, "城市未开通");
        return pricing.rules(cityCode).stream().filter(r -> city.carTypes().contains(r.get("vehicle_type"))).toList();
    }

    @PostMapping("/rules")
    public Object rule(@RequestHeader(value = "Authorization", required = false) String a,
        @Valid @RequestBody CityServiceCatalog.Price r) {
        role(auth.user(a), "ADMIN");
        return catalog.publish(r.cityCode(), r);
    }

    @PostMapping("/preview")
    public Object preview(@RequestHeader(value = "Authorization", required = false) String a,
        @Valid @RequestBody Preview p) {
        role(auth.user(a), "ADMIN");
        var r = p.rule();
        ApiError.require(r.cityCode() != null, 400, "请选择城市");
        ApiError.require(VehicleTypes.ALL.containsKey(r.vehicleType()) && !areas.one(r.cityCode()).archived(), 400,
            "城市或车型不可用");
        return PricingService.details(java.util.Map.of("base_amount", r.baseAmount(), "included_km", r.includedKm(),
            "per_km", r.perKm(), "per_minute", r.perMinute(), "version", "预览"), p.distanceKm(), p.minutes());
    }

    @PostMapping({"/quotes", "/orders/{id}/bill", "/orders/{id}/settle-and-request"})
    public void retired(@RequestHeader(value = "Authorization", required = false) String a) {
        auth.user(a);
        throw new ApiError.Failure(410, "手填里程接口已停用，请按地图路线预估，实际账单由行程自动生成");
    }

    @GetMapping("/orders/{id}/bill")
    public Object bill(@RequestHeader(value = "Authorization", required = false) String a, @PathVariable long id) {
        return pricing.bill(auth.user(a), id);
    }
}
