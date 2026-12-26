package cn.npu.ride;

import java.math.BigDecimal;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.ride.ApiError.require;

/** 仅使用已出账的计量事实。逐单计价、逐单分账，不能用汇总后乘费率替代。 */
@RestController
@RequestMapping("/api/pricing")
public class FareImpactController {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final ServiceAreas areas;

    public FareImpactController(JdbcTemplate db, AuthService auth, ServiceAreas areas) {
        this.db = db;
        this.auth = auth;
        this.areas = areas;
    }

    public record Scenario(@NotNull @Valid CityServiceCatalog.Price rule, @Min(1) @Max(500) int limit) {
    }

    public record Amounts(BigDecimal passenger, BigDecimal driver, BigDecimal platform) {
    }

    public record Comparison(int count, int higher, int lower, int same, Amounts historical, Amounts proposed) {
    }

    private static final class Totals {
        BigDecimal gross = BigDecimal.ZERO;
        BigDecimal platform = BigDecimal.ZERO;

        void add(BigDecimal amount, BigDecimal rate) {
            gross = gross.add(amount);
            platform = platform.add(SplitService.split(amount, rate).platform());
        }

        Amounts result() {
            return new Amounts(gross, gross.subtract(platform), platform);
        }
    }

    @PostMapping("/impact")
    @Transactional(readOnly = true)
    public Comparison simulate(@RequestHeader(value = "Authorization", required = false) String token,
        @Valid @RequestBody Scenario scenario) {
        AuthService.role(auth.user(token), "ADMIN");
        var r = scenario.rule();
        require(r.cityCode() != null && VehicleTypes.ALL.containsKey(r.vehicleType())
            && !areas.one(r.cityCode()).archived(), 400, "请选择有效的城市和车型");
        var prices = Map.<String, Object>of("base_amount", r.baseAmount(), "included_km", r.includedKm(), "per_km",
            r.perKm(), "per_minute", r.perMinute());
        var original = new Totals();
        var proposed = new Totals();
        int[] counts = new int[3];
        db.query("""
            SELECT b.amount,b.distance_km,b.duration_minutes,COALESCE(s.platform_rate,0) AS rate
            FROM fare_bills b JOIN fare_rules r ON r.id=b.rule_id
            LEFT JOIN money_order_splits s ON s.order_id=b.order_id
            WHERE r.city_code=? AND r.vehicle_type=?
            ORDER BY b.created_at DESC,b.order_id DESC LIMIT ?
            """, (RowCallbackHandler)row -> {
            var amount = row.getBigDecimal("amount");
            var next = PricingService.calculate(prices, row.getBigDecimal("distance_km"),
                row.getBigDecimal("duration_minutes"));
            var rate = row.getBigDecimal("rate");
            original.add(amount, rate);
            proposed.add(next, rate);
            counts[Integer.signum(next.compareTo(amount)) + 1]++;
        }, r.cityCode(), r.vehicleType(), scenario.limit());
        return new Comparison(counts[0] + counts[1] + counts[2], counts[2], counts[0], counts[1], original.result(),
            proposed.result());
    }
}
