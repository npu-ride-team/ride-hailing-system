package cn.npu.ride;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.ride.AuthService.role;

@RestController
@RequestMapping("/api")
public class DriverEligibilityController {
    private final AuthService auth;
    private final DriverEligibilityService eligibility;

    public DriverEligibilityController(AuthService auth, DriverEligibilityService eligibility) {
        this.auth = auth;
        this.eligibility = eligibility;
    }

    public record Vehicle(@NotBlank String plateNo, @NotBlank String vehicleType, @Size(max = 240) String feedback) {
    }

    public record Restriction(@NotNull Boolean disabled, @Size(max = 120) String reason) {
    }

    public record ServicePreferences(@NotBlank String plateNo, @NotBlank String vehicleType,
        @NotNull @Size(max = 2) List<@NotBlank String> additionalServiceTypes) {
    }

    @GetMapping("/driver/eligibility")
    public Map<String, Object> own(@RequestHeader(value = "Authorization", required = false) String bearer) {
        var user = auth.user(bearer);
        role(user, "DRIVER");
        return eligibility.detail(user.id());
    }

    @PutMapping("/driver/additional-services")
    public Map<String, Object> services(@RequestHeader(value = "Authorization", required = false) String bearer,
        @Valid @RequestBody ServicePreferences request) {
        var user = auth.user(bearer);
        role(user, "DRIVER");
        return eligibility.setAdditionalServices(user.id(), request.plateNo(), request.vehicleType(),
            request.additionalServiceTypes());
    }

    @GetMapping("/admin/drivers/{id}/vehicle/archive")
    public DriverEligibilityService.MissingVehicle
        missing(@RequestHeader(value = "Authorization", required = false) String bearer, @PathVariable long id) {
        role(auth.user(bearer), "ADMIN");
        return eligibility.missingVehicle(id);
    }

    @PostMapping("/admin/drivers/{id}/vehicle/archive")
    public VehicleArchive.Vehicle restore(@RequestHeader(value = "Authorization", required = false) String bearer,
        @PathVariable long id, @RequestBody VehicleArchive.Vehicle vehicle) {
        var admin = auth.user(bearer);
        role(admin, "ADMIN");
        return eligibility.restoreVehicle(id, vehicle, admin.id());
    }

    @PutMapping("/admin/drivers/{id}/vehicle")
    public Map<String, Object> bind(@RequestHeader(value = "Authorization", required = false) String bearer,
        @PathVariable long id, @Valid @RequestBody Vehicle vehicle) {
        var admin = auth.user(bearer);
        role(admin, "ADMIN");
        return eligibility.bind(id, vehicle.plateNo(), vehicle.vehicleType(), admin.id());
    }

    @DeleteMapping("/admin/drivers/{id}/vehicle")
    public Map<String, Object> unbind(@RequestHeader(value = "Authorization", required = false) String bearer,
        @PathVariable long id) {
        var admin = auth.user(bearer);
        role(admin, "ADMIN");
        return eligibility.unbind(id, admin.id());
    }

    @PutMapping("/admin/drivers/{id}/disabled")
    public Map<String, Object> disable(@RequestHeader(value = "Authorization", required = false) String bearer,
        @PathVariable long id, @Valid @RequestBody Restriction restriction) {
        role(auth.user(bearer), "ADMIN");
        return eligibility.setDisabled(id, restriction.disabled(), restriction.reason());
    }
}
