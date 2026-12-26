package cn.npu.pricing;

import org.junit.jupiter.api.Test;

import static cn.npu.pricing.Fares.Fee;
import static cn.npu.pricing.Fares.Rule;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RoundingBoundaryTest {
    @Test
    void onlyTotalIsRoundedAndDistanceNeverGoesNegative() {
        // Multiplication and division are indistinguishable with unit rates alone.
        var standard = new Rule("normal", "XIAN", "STANDARD", 2, 1000, 3000, 200, 10);
        assertEquals(new Fee(1000, 400, 100, 1500), standard.calculate(5000, 600));
        var rule = new Rule("rate", "XIAN", "STANDARD", 1, 1000, 3000, 1, 1);
        assertEquals(new Fee(1000, 0, 0, 1000), rule.calculate(1, 0));
        assertEquals(new Fee(1000, 0, 0, 1000), rule.calculate(3000, 29));
        assertEquals(new Fee(1000, 0, 1, 1001), rule.calculate(3000, 30));
        assertEquals(new Fee(1000, 0, 1, 1001), rule.calculate(3400, 24));
        assertEquals(new Fee(1000, 1, 0, 1001), rule.calculate(3500, 24));
        assertEquals(new Fee(1000, 2, 3, 1005), rule.calculate(5000, 180));
    }
}
