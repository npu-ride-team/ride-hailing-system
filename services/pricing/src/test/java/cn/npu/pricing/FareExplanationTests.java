package cn.npu.pricing;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import static cn.npu.pricing.Fares.City;
import static cn.npu.pricing.Fares.Document;
import static cn.npu.pricing.Fares.QuoteInput;
import static cn.npu.pricing.Fares.RateInput;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"d.internal-token=test-secret",
    "spring.datasource.url=jdbc:h2:mem:explanations;MODE=MySQL;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
@Transactional
class FareExplanationTests {
    @Autowired
    Pricing pricing;
    @Autowired
    JdbcTemplate db;
    @Autowired
    MockMvc http;
    @MockitoBean
    Peers peers;

    @BeforeEach
    void prepareCity() {
        pricing.updateCity(new City("XIAN", "西安", true));
        when(peers.identity("Bearer rider")).thenReturn(new Peers.Identity(2L, "PASSENGER"));
        when(peers.identity("Bearer outsider")).thenReturn(new Peers.Identity(3L, "PASSENGER"));
    }

    Document trip(long estimatedMeters, long estimatedSeconds, long actualMeters, long actualSeconds) {
        when(peers.route("route"))
            .thenReturn(new Peers.Route("route", "XIAN", estimatedMeters, estimatedSeconds, null));
        Document quote = pricing.quote(2L, new QuoteInput("XIAN", "STANDARD", "route"));
        when(peers.order(43L)).thenReturn(new Peers.Order(43L, 2L, 10L, "FINISHED", quote.id(), "XIAN"));
        when(peers.measurement(43L))
            .thenReturn(new Peers.Route("route", "XIAN", actualMeters, actualSeconds, "trip-v1"));
        pricing.settle(43L, new Peers.Identity(10L, "DRIVER"));
        return quote;
    }

    ResultActions explain(String user) throws Exception {
        return http.perform(get("/api/pricing/orders/43/fare-explanation").header("Authorization", "Bearer " + user));
    }

    @Test
    void assistantCitesPinnedRuleAndRejectsForeignBills() throws Exception {
        var rule = pricing.publish(new RateInput("XIAN", "STANDARD", 1000L, 3000L, 200L, 10L));
        var quote = trip(5000, 600, 7000, 1200);
        pricing.publish(new RateInput("XIAN", "STANDARD", 3000L, 0L, 300L, 20L));
        var endpoint = "/api/pricing/orders/43/assistant";
        String input = "{\"question\":\"为什么实际车费和预估不一样？\"}";
        http.perform(
            post(endpoint).header("Authorization", "Bearer rider").contentType("application/json").content(input))
            .andExpect(status().isOk()).andExpect(jsonPath("$.intent").value("TOTAL"))
            .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("增加5.00元")))
            .andExpect(jsonPath("$.citation.quoteId").value(quote.id()))
            .andExpect(jsonPath("$.citation.ruleId").value(rule.id()));
        http.perform(
            post(endpoint).header("Authorization", "Bearer outsider").contentType("application/json").content(input))
            .andExpect(status().isForbidden());
        http.perform(post(endpoint).header("Authorization", "Bearer rider").contentType("application/json")
            .content("{\"question\":\"天气怎么样\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.intent").value("OTHER")).andExpect(jsonPath("$.citation").doesNotExist());
        http.perform(post(endpoint).header("Authorization", "Bearer rider").contentType("application/json")
            .content("{\"question\":\"  \"}")).andExpect(status().isBadRequest());
    }

    @Test
    void usesLinkedExpiredQuoteEvenWhenNewRateAndAnotherQuoteExist() throws Exception {
        pricing.publish(new RateInput("XIAN", "STANDARD", 1000L, 3000L, 200L, 10L));
        var original = trip(5000, 600, 7000, 1200);
        db.update("UPDATE pricing_quote SET expires_at=0 WHERE id=?", original.id());
        pricing.publish(new RateInput("XIAN", "STANDARD", 2000L, 3000L, 300L, 20L));
        pricing.quote(2L, new QuoteInput("XIAN", "STANDARD", "route"));

        explain("rider").andExpect(status().isOk()).andExpect(jsonPath("$.quote.id").value(original.id()))
            .andExpect(jsonPath("$.bill.quoteId").value(original.id())).andExpect(jsonPath("$.bill.orderId").value(43))
            .andExpect(jsonPath("$.bill.ruleVersion").value(1)).andExpect(jsonPath("$.quote.amountFen").value(1500))
            .andExpect(jsonPath("$.bill.amountFen").value(2000)).andExpect(jsonPath("$.change.baseFen").value(0))
            .andExpect(jsonPath("$.change.distanceFen").value(400)).andExpect(jsonPath("$.change.timeFen").value(100))
            .andExpect(jsonPath("$.change.amountFen").value(500));
        explain("outsider").andExpect(status().isForbidden());
    }

    @Test
    void usesPersistedRoundedValuesWhenActualTripCostsLess() throws Exception {
        pricing.publish(new RateInput("XIAN", "STANDARD", 1000L, 0L, 1L, 1L));
        trip(500, 40, 400, 0);
        explain("rider").andExpect(status().isOk()).andExpect(jsonPath("$.change.distanceFen").value(-1))
            .andExpect(jsonPath("$.change.timeFen").value(0)).andExpect(jsonPath("$.change.amountFen").value(-1));
    }
}
