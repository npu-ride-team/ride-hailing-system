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
    public PricingController(AuthService auth,PricingService pricing){this.auth=auth;this.pricing=pricing;}
    public record City(@NotBlank @Pattern(regexp="[A-Z0-9_]{2,20}") String code,@NotBlank @Size(max=40) String name,@NotNull Boolean enabled){}
    public record Rule(@NotBlank @Pattern(regexp="[A-Z0-9_]{2,20}") String cityCode,@NotBlank @Pattern(regexp="[A-Z0-9_]{2,20}") String vehicleType,
        @NotNull @DecimalMin("0.01") @DecimalMax("99999") @Digits(integer=5,fraction=2) BigDecimal baseAmount,
        @NotNull @DecimalMin("0") @DecimalMax("1000") @Digits(integer=4,fraction=2) BigDecimal includedKm,
        @NotNull @DecimalMin("0") @DecimalMax("9999") @Digits(integer=4,fraction=2) BigDecimal perKm,
        @NotNull @DecimalMin("0") @DecimalMax("9999") @Digits(integer=4,fraction=2) BigDecimal perMinute){}
    public record Quote(@NotBlank @Size(max=20) String cityCode,@NotBlank @Size(max=20) String vehicleType,@NotBlank @Size(max=120) String routeId,
        @Valid TripRoute route,
        @NotNull @DecimalMin("0.01") @DecimalMax("1000") @Digits(integer=4,fraction=2) BigDecimal distanceKm,
        @NotNull @DecimalMin("0") @DecimalMax("10080") @Digits(integer=5,fraction=2) BigDecimal durationMinutes){}
    public record Settlement(@NotBlank @Size(max=36) String quoteId,
        @NotNull @DecimalMin("0.01") @DecimalMax("1000") @Digits(integer=4,fraction=2) BigDecimal distanceKm,
        @NotNull @DecimalMin("0") @DecimalMax("10080") @Digits(integer=5,fraction=2) BigDecimal durationMinutes){}
    public record ActualTrip(
        @NotNull @DecimalMin("0.01") @DecimalMax("1000") @Digits(integer=4,fraction=2) BigDecimal distanceKm,
        @NotNull @DecimalMin("0") @DecimalMax("10080") @Digits(integer=5,fraction=2) BigDecimal durationMinutes) {}

    @PostMapping("/orders/{id}/settle-and-request")
    public Object settleAndRequest(@RequestHeader(value="Authorization",required=false) String bearer,
                                   @PathVariable long id, @Valid @RequestBody ActualTrip actual) {
        return pricing.settleAndRequest(auth.user(bearer), id, actual.distanceKm(), actual.durationMinutes());
    }
    @GetMapping("/cities") public Object cities(@RequestHeader(value="Authorization",required=false) String a){return pricing.cities(auth.user(a).role().equals("ADMIN"));}
    @PostMapping("/cities") public Object city(@RequestHeader(value="Authorization",required=false) String a,@Valid @RequestBody City r){role(auth.user(a),"ADMIN");return pricing.city(r.code(),r.name(),r.enabled());}
    @GetMapping("/rules") public Object rules(@RequestHeader(value="Authorization",required=false) String a,@RequestParam String cityCode){auth.user(a);return pricing.rules(cityCode);}
    @PostMapping("/rules") public Object rule(@RequestHeader(value="Authorization",required=false) String a,@Valid @RequestBody Rule r){role(auth.user(a),"ADMIN");return pricing.rule(r.cityCode(),r.vehicleType(),r.baseAmount(),r.includedKm(),r.perKm(),r.perMinute());}
    @PostMapping("/quotes")
    public Object quote(@RequestHeader(value="Authorization",required=false) String a,@Valid @RequestBody Quote r) {
        var u = auth.user(a);
        role(u,"PASSENGER");
        return pricing.quote(u.id(),r.cityCode(),r.vehicleType(),r.routeId(),r.distanceKm(),r.durationMinutes(),r.route());
    }
    @PostMapping("/orders/{id}/bill") public Object settle(@RequestHeader(value="Authorization",required=false) String a,@PathVariable long id,@Valid @RequestBody Settlement r){return pricing.settle(auth.user(a),id,r.quoteId(),r.distanceKm(),r.durationMinutes());}
    @GetMapping("/orders/{id}/bill") public Object bill(@RequestHeader(value="Authorization",required=false) String a,@PathVariable long id){return pricing.bill(auth.user(a),id);}
}
