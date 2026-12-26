package cn.npu.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Fees in fen, distances in metres, elapsed time in seconds. */
final class Fares {
    static final String CODE = "[A-Z0-9_]{2,20}";

    @JsonIgnoreProperties("status")
    record City(@NotBlank @Pattern(regexp = CODE) String code, @NotBlank @Size(max = 60) String name,
        @NotNull Boolean enabled) {
    }

    record CityInfo(String code, String name, boolean enabled, String status) {
        void requireOpen() {
            PricingError.check(!"CHECKING".equals(status), 409, "城市正在核验停用，请稍后重试");
            PricingError.check(enabled, 409, "城市已停用");
        }
    }

    record RateInput(@NotBlank @Pattern(regexp = CODE) String cityCode,
        @NotBlank @Pattern(regexp = CODE) String vehicleType, @NotNull @Min(1) @Max(9999999) Long baseFen,
        @NotNull @Min(0) @Max(1000000) Long includedMeters, @NotNull @Min(0) @Max(999999) Long perKmFen,
        @NotNull @Min(0) @Max(999999) Long perMinuteFen) {
    }

    record QuoteInput(@NotBlank @Pattern(regexp = CODE) String cityCode,
        @NotBlank @Pattern(regexp = CODE) String vehicleType,
        @NotBlank @Pattern(regexp = "[a-zA-Z0-9_-]{1,120}") String routeId) {
    }

    record Rule(String id, String cityCode, String vehicleType, int ruleVersion, long baseFen, long includedMeters,
        long perKmFen, long perMinuteFen) {
        Fee calculate(long meters, long seconds) {
            // Combine exact fractions first, preserving the historical total-rounded-once policy.
            long distanceUnits = Math.max(0, meters - includedMeters) * perKmFen * 3;
            long timeUnits = seconds * perMinuteFen * 50;
            long variable = round(distanceUnits + timeUnits);
            long distance = round(distanceUnits);
            return new Fee(baseFen, distance, variable - distance, baseFen + variable);
        }

        private long round(long units) {
            return BigDecimal.valueOf(units).divide(BigDecimal.valueOf(3000), 0, RoundingMode.HALF_UP).longValueExact();
        }
    }

    record Fee(long baseFen, long distanceFen, long timeFen, long amountFen) {
    }

    record Document(String id, String quoteId, Long orderId, long passengerId, String routeId, String measurementRef,
        String cityCode, String vehicleType, int ruleVersion, long distanceMeters, long durationSeconds, long baseFen,
        long distanceFen, long timeFen, long amountFen, Instant expiresAt, long nightFen, long holidayFen) {
        // baseFen includes the two fixed supplements, preserving the original three-part total.
        Document(String id, String quoteId, Long orderId, long passengerId, String routeId, String measurementRef,
            String cityCode, String vehicleType, int ruleVersion, long distanceMeters, long durationSeconds,
            long baseFen, long distanceFen, long timeFen, long amountFen, Instant expiresAt) {
            this(id, quoteId, orderId, passengerId, routeId, measurementRef, cityCode, vehicleType, ruleVersion,
                distanceMeters, durationSeconds, baseFen, distanceFen, timeFen, amountFen, expiresAt, 0L, 0L);
        }
    }

    private Fares() {}
}
