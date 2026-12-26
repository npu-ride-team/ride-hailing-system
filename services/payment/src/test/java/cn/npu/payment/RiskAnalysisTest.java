package cn.npu.payment;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RiskAnalysisTest extends FundsTestSupport {
    @Test
    void ranksSimilarReviewExamplesAndDoesNotInventCausesForUnfamiliarAmounts() {
        for (var item : Map.of(2001L, "舍入", -2000L, "方向", 4000L, "重复", 200000L, "单位", 79000L, "比对").entrySet()) {
            long actual = item.getKey();
            var diff = new ItemReconciliation.Difference("INCOME", "example", driver, orderId, 2000, actual,
                actual - 2000, "流水金额不符");
            assertTrue(DifferenceGuide.suggest(diff).contains(item.getValue()), item.toString());
        }
    }

    @Test
    void burstAndExtremeAreSeparateAndEvidenceIsReadOnly() {
        var rows = new ArrayList<RiskAnalysis.Event>();
        for (int i = 0; i < 8; i++) {
            rows.add(new RiskAnalysis.Event("id" + i, i < 4 ? 1 : i, i == 7 ? 4500 : 100,
                Instant.EPOCH.plusSeconds(i * 200L)));
        }
        var signals = RiskAnalysis.detect("提现", rows);
        assertEquals(List.of("高频提现", "提现金额偏高"), signals.stream().map(RiskAnalysis.Alert::title).toList());
        assertEquals("id7", signals.get(1).referenceId());
        rows.remove(0);
        assertTrue(RiskAnalysis.detect("退款", rows).isEmpty());
        for (int i = 0; i < 8; i++) {
            rows.add(new RiskAnalysis.Event("other" + i, 20 + i, 100 + i, Instant.EPOCH));
        }
        var outliers = RiskAnalysis.detect("退款", rows);
        assertEquals(1, outliers.size());
        assertEquals("id7", outliers.get(0).referenceId());
    }

    @Test
    void onlyAdminSeesDifferencesAndNothingIsReposted() throws Exception {
        when(peers.identity("staff")).thenReturn(admin);
        when(peers.identity("rider")).thenReturn(passenger);
        pay("test", "ALIPAY", "SUCCESS");
        store.db.update("UPDATE entries SET delta_fen=1999 WHERE owner_id=?", driver);
        api.perform(get("/api/finance/risk-analysis").header("Authorization", "rider"))
            .andExpect(status().isForbidden());
        api.perform(get("/api/finance/risk-analysis").header("Authorization", "staff")).andExpect(status().isOk())
            .andExpect(jsonPath("$.differences").value(1)).andExpect(jsonPath("$.alerts[0].amountFen").value(1999));
        assertEquals(1, store.count("SELECT COUNT(*) FROM fund_journal"));
        assertEquals(2000, balance(driver));
    }
}
