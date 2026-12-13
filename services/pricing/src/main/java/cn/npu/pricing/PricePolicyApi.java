package cn.npu.pricing;

import java.util.List;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import static cn.npu.pricing.PricePolicies.*;

@RestController
@RequestMapping("/api/pricing/policies")
class PricePolicyApi {
    private final PricePolicies policies;
    private final Peers peers;

    PricePolicyApi(PricePolicies policies, Peers peers) {
        this.policies = policies;
        this.peers = peers;
    }

    private long admin(String auth) {
        var user = peers.identity(auth);
        user.requireRole("ADMIN");
        return user.id();
    }

    @GetMapping
    List<Policy> list(@RequestHeader(name="Authorization",required=false) String auth,
                      @RequestParam String cityCode, @RequestParam String vehicleType,
                      @RequestParam(defaultValue="0") int page) {
        admin(auth);
        return policies.list(cityCode, vehicleType, page);
    }

    @GetMapping("/versions")
    Versions versions(@RequestHeader(name="Authorization",required=false) String auth,
                      @RequestParam String cityCode, @RequestParam String vehicleType,
                      @RequestParam(defaultValue="0") int page) {
        admin(auth);
        return policies.versions(cityCode,vehicleType,page);
    }

    @PostMapping
    Policy draft(@RequestHeader(name="Authorization",required=false) String auth, @Valid @RequestBody Draft input) {
        return policies.draft(input,admin(auth));
    }

    @PostMapping("/{id}/{action}")
    Policy change(@RequestHeader(name="Authorization",required=false) String auth, @PathVariable String id,
                  @PathVariable Action action) {
        return policies.change(id,action,admin(auth));
    }

    @PostMapping("/simulate")
    Comparison simulate(@RequestHeader(name="Authorization",required=false) String auth,
                        @Valid @RequestBody Trial trial) {
        admin(auth);
        return policies.simulate(trial);
    }
}
