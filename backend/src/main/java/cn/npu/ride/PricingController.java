package cn.npu.ride;

import java.math.BigDecimal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import static cn.npu.ride.AuthService.role;

@RestController
@RequestMapping("/api/pricing")
public class PricingController {
    private final AuthService auth;private final PricingService pricing;
    private final ServiceAreas areas;
    public PricingController(AuthService auth,PricingService pricing, ServiceAreas areas){this.auth=auth;this.pricing=pricing;this.areas=areas;}
    public record City(@NotBlank @Pattern(regexp="[A-Z0-9_]{2,20}") String code,@NotBlank @Size(max=40) String name,@NotNull Boolean enabled,Double lng,Double lat,Integer radius,boolean archived){}
    public record Rule(@NotBlank @Pattern(regexp="[A-Z0-9_]{2,20}") String cityCode,@NotBlank @Pattern(regexp="[A-Z0-9_]{2,20}") String vehicleType,
        @NotNull @DecimalMin("0.01") @DecimalMax("99999") @Digits(integer=5,fraction=2) BigDecimal baseAmount,
        @NotNull @DecimalMin("0") @DecimalMax("1000") @Digits(integer=4,fraction=2) BigDecimal includedKm,
        @NotNull @DecimalMin("0") @DecimalMax("9999") @Digits(integer=4,fraction=2) BigDecimal perKm,
        @NotNull @DecimalMin("0") @DecimalMax("9999") @Digits(integer=4,fraction=2) BigDecimal perMinute){}
    public record Preview(@Valid @NotNull Rule rule,
            @NotNull @DecimalMin("0.1") @DecimalMax("200") BigDecimal distanceKm,
            @NotNull @DecimalMin("0") @DecimalMax("10080") BigDecimal minutes) {}

    @GetMapping("/cities")
    public Object cities(@RequestHeader(value="Authorization",required=false) String a) {
        return pricing.cities(auth.user(a).role().equals("ADMIN"));
    }
    @GetMapping("/vehicles")
    public Object vehicles(@RequestHeader(value="Authorization",required=false) String a) {
        auth.user(a);
        return VehicleTypes.ALL;
    }
    @PostMapping("/cities")
    public Object city(@RequestHeader(value="Authorization",required=false) String a,@Valid @RequestBody City r) {
        role(auth.user(a),"ADMIN");
        return areas.save(r.code(),r.name(),r.enabled(),r.lng(),r.lat(),r.radius(),r.archived());
    }
    @GetMapping("/rules")
    public Object rules(@RequestHeader(value="Authorization",required=false) String a,@RequestParam String cityCode) {
        boolean admin="ADMIN".equals(auth.user(a).role());
        if (!admin) ApiError.require(areas.one(cityCode).open(),409,"城市未开通");
        return pricing.rules(cityCode).stream().filter(r->admin || VehicleTypes.ALL.containsKey(r.get("vehicle_type"))).toList();
    }
    @PostMapping("/rules")
    public Object rule(@RequestHeader(value="Authorization",required=false) String a,@Valid @RequestBody Rule r) {
        role(auth.user(a),"ADMIN");
        return pricing.rule(r.cityCode(),r.vehicleType(),r.baseAmount(),r.includedKm(),r.perKm(),r.perMinute());
    }
    @PostMapping("/preview")
    public Object preview(@RequestHeader(value="Authorization",required=false) String a,@Valid @RequestBody Preview p) {
        role(auth.user(a),"ADMIN");
        var r=p.rule();
        ApiError.require(VehicleTypes.ALL.containsKey(r.vehicleType()) && !areas.one(r.cityCode()).archived(),400,"城市或车型不可用");
        return PricingService.details(java.util.Map.of("base_amount",r.baseAmount(),"included_km",r.includedKm(),
                "per_km",r.perKm(),"per_minute",r.perMinute(),"version","预览"),p.distanceKm(),p.minutes());
    }

    @PostMapping({"/quotes","/orders/{id}/bill","/orders/{id}/settle-and-request"})
    public void retired(@RequestHeader(value="Authorization",required=false) String a) {
        auth.user(a);
        throw new ApiError.Failure(410,"手填里程接口已停用，请按地图路线预估，实际账单由行程自动生成");
    }

    @GetMapping("/orders/{id}/bill")
    public Object bill(@RequestHeader(value="Authorization",required=false) String a,@PathVariable long id) {
        return pricing.bill(auth.user(a),id);
    }
}
