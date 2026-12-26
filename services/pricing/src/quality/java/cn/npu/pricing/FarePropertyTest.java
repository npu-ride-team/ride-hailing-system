package cn.npu.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;

import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.LongRange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FarePropertyTest {
    @Property(tries = 1500, seed = "231207")
    void monotonicAndRoundedOnce(@ForAll @LongRange(min = 1, max = 999999) long metres,
        @ForAll @LongRange(min = 0, max = 604799) long seconds,
        @ForAll @LongRange(min = 0, max = 1000000) long included, @ForAll @LongRange(min = 0, max = 999999) long km,
        @ForAll @LongRange(min = 0, max = 999999) long minute, @ForAll @LongRange(min = 1, max = 9999999) long base) {
        var rule = new Fares.Rule("v1", "XIAN", "STANDARD", 1, base, included, km, minute);
        var fee = rule.calculate(metres, seconds);
        var distance = BigDecimal.valueOf(Math.max(0, metres - included) * km, 3);
        long variable = distance.multiply(BigDecimal.valueOf(60)).add(BigDecimal.valueOf(seconds * minute))
            .divide(BigDecimal.valueOf(60), 0, RoundingMode.HALF_UP).longValueExact();
        assertEquals(base + variable, fee.amountFen());
        assertEquals(fee.amountFen(), fee.baseFen() + fee.distanceFen() + fee.timeFen());
        assertTrue(fee.distanceFen() >= 0 && fee.timeFen() >= 0);
        assertTrue(fee.amountFen() <= rule.calculate(metres + 1, seconds).amountFen());
        assertTrue(fee.amountFen() <= rule.calculate(metres, seconds + 1).amountFen());
    }
}
