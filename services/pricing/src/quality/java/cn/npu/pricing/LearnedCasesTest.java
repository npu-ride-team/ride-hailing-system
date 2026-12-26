package cn.npu.pricing;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LearnedCasesTest {
    @Test
    @EnabledIfSystemProperty(named = "d.learnedCases", matches = "true")
    void generatedInputsAgreeWithIndependentOracle() throws Exception {
        var rows = Files.readAllLines(Path.of("target/quality/learned-cases.csv"));
        assertTrue(rows.size() > 1500);
        for (String row : rows) {
            long[] v = Arrays.stream(row.split(",")).mapToLong(Long::parseLong).toArray();
            assertEquals(5, v.length);
            var rule = new Fares.Rule("sample", "CITY", "STANDARD", 1, 1000, 3000, v[0], v[1]);
            assertEquals(v[4], rule.calculate(v[2], v[3]).amountFen(), row);
        }
        System.out.println("Verified generated fare cases: " + rows.size());
    }
}
