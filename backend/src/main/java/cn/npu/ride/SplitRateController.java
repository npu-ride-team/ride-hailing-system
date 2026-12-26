package cn.npu.ride;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/finance/rates")
public class SplitRateController {
    private final AuthService auth;
    private final SplitService splits;

    public SplitRateController(AuthService auth, SplitService splits) {
        this.auth = auth;
        this.splits = splits;
    }

    public record Change(@NotBlank @Size(max = 32) String cityCode, @NotBlank @Size(max = 32) String vehicleType,
        @NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal platformRate,
        @NotBlank @Size(max = 72) String password) {
    }

    @GetMapping
    public List<SplitService.Rate> rates(@RequestHeader(value = "Authorization", required = false) String bearer,
        @RequestParam(defaultValue = "") String cityCode) {
        var user = auth.user(bearer);
        AuthService.role(user, "ADMIN");
        return splits.rates(user, cityCode);
    }

    @PutMapping
    public SplitService.Rate change(@RequestHeader(value = "Authorization", required = false) String bearer,
        @Valid @RequestBody Change change) {
        var user = auth.user(bearer);
        AuthService.role(user, "ADMIN");
        return splits.saveRate(user, change.cityCode(), change.vehicleType(), change.platformRate(), change.password());
    }
}
