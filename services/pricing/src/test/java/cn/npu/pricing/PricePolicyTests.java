package cn.npu.pricing;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import static cn.npu.pricing.Fares.City;
import static cn.npu.pricing.Fares.Document;
import static cn.npu.pricing.Fares.QuoteInput;
import static cn.npu.pricing.Fares.RateInput;
import static cn.npu.pricing.PricePolicies.Action.APPROVE;
import static cn.npu.pricing.PricePolicies.Action.PUBLISH;
import static cn.npu.pricing.PricePolicies.Action.WITHDRAW;
import static cn.npu.pricing.PricePolicies.Comparison;
import static cn.npu.pricing.PricePolicies.Draft;
import static cn.npu.pricing.PricePolicies.Policy;
import static cn.npu.pricing.PricePolicies.Schedule;
import static cn.npu.pricing.PricePolicies.Supplement;
import static cn.npu.pricing.PricePolicies.Trial;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"d.internal-token=local", "D_POLICY_INDEPENDENT_REVIEW=true",
    "spring.datasource.url=jdbc:h2:mem:policies;MODE=MySQL;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
@Transactional
class PricePolicyTests {
    @Autowired
    Pricing pricing;
    @Autowired
    PricePolicies policies;
    @Autowired
    JdbcTemplate db;
    @Autowired
    MockMvc http;
    @Autowired
    ObjectMapper json;
    @MockitoBean
    Peers peers;
    @MockitoBean
    Clock clock;

    final Instant at = Instant.parse("2027-01-01T22:00:00+08:00");
    final RateInput rate = new RateInput("XIAN", "STANDARD", 1100L, 3000L, 200L, 10L);
    final Schedule times = new Schedule(22, 6, 200L, List.of(LocalDate.parse("2027-01-01")), 300L);
    final Draft proposal = new Draft(rate, times, at);
    final QuoteInput trip = new QuoteInput("XIAN", "STANDARD", "route");

    private void setTime(Instant now) {
        when(clock.instant()).thenReturn(now);
        when(clock.millis()).thenReturn(now.toEpochMilli());
    }

    @BeforeEach
    void prepare() {
        setTime(at.minusSeconds(10));
        pricing.updateCity(new City("XIAN", "西安", true));
        pricing.publish(new RateInput("XIAN", "STANDARD", 1000L, 3000L, 200L, 10L));
        when(peers.route("route")).thenReturn(new Peers.Route("route", "XIAN", 5000L, 600L, null));
        when(peers.identity("Bearer rider")).thenReturn(new Peers.Identity(2L, "PASSENGER"));
        when(peers.identity("Bearer author")).thenReturn(new Peers.Identity(7L, "ADMIN"));
        when(peers.identity("Bearer reviewer")).thenReturn(new Peers.Identity(8L, "ADMIN"));
    }

    private Policy publish(Draft draft) {
        var id = policies.draft(draft, 7).id();
        policies.change(id, APPROVE, 8);
        return policies.change(id, PUBLISH, 7);
    }

    @Test
    void citySearchFiltersBeforePagingAndTreatsWildcardsLiterally() throws Exception {
        for (int i = 1; i <= 21; i++) {
            String suffix = "%02d".formatted(i);
            pricing.updateCity(new City("CITY_" + suffix, "城市" + suffix, true));
        }
        db.update("INSERT INTO pricing_city(code,name,enabled) VALUES ('CITYX21','城市停用',FALSE)");
        String path = "/api/pricing/cities";
        http.perform(get(path).param("q", "城市").param("page", "1").header("Authorization", "Bearer rider"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].code").value("CITY_21"));
        http.perform(get(path).param("q", " city_21 ").header("Authorization", "Bearer author"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].code").value("CITY_21"));
        http.perform(get(path).param("q", "停用").header("Authorization", "Bearer author")).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].enabled").value(false));
        http.perform(get(path).param("q", "%").header("Authorization", "Bearer rider")).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(0));
        http.perform(get(path).param("q", "x".repeat(61)).header("Authorization", "Bearer rider"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void onlyAdministratorsCanCompareAllPublishedSnapshotsForOneVehicle() throws Exception {
        for (int i = 2; i <= 10; i++) {
            pricing.publish(rate);
        }
        pricing.publish(new RateInput("XIAN", "XL", 1500L, 3000L, 200L, 10L));
        Policy pending = publish(proposal);
        policies.draft(proposal, 7);
        String path = "/api/pricing/policies/versions?cityCode=XIAN&vehicleType=STANDARD";
        http.perform(get(path).header("Authorization", "Bearer rider")).andExpect(status().isForbidden());
        http.perform(get(path).header("Authorization", "Bearer author")).andExpect(status().isOk())
            .andExpect(jsonPath("$.hasMore").value(true)).andExpect(jsonPath("$.items.length()").value(10))
            .andExpect(jsonPath("$.items[0].state").value("SCHEDULED"))
            .andExpect(jsonPath("$.items[0].rate.ruleVersion").value(11))
            .andExpect(jsonPath("$.items[0].schedule.nightFen").value(200))
            .andExpect(jsonPath("$.items[9].rate.ruleVersion").value(2));
        http.perform(get(path).param("page", "1").header("Authorization", "Bearer author")).andExpect(status().isOk())
            .andExpect(jsonPath("$.hasMore").value(false)).andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].rate.baseFen").value(1000));
        http.perform(get(path).param("page", "-1").header("Authorization", "Bearer author"))
            .andExpect(status().isBadRequest());
        String publicRules = "/api/pricing/rules?cityCode=XIAN";
        http.perform(get(publicRules).header("Authorization", "Bearer rider")).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].ruleVersion").value(10));
        policies.change(pending.id(), WITHDRAW, 7);
        setTime(at.plusSeconds(1));
        http.perform(get(path).header("Authorization", "Bearer author")).andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].state").value("WITHDRAWN"))
            .andExpect(jsonPath("$.items[0].schedule.holidayFen").value(300));
        http.perform(get(publicRules).header("Authorization", "Bearer rider")).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].ruleVersion").value(10));
    }

    @Test
    void halfOpenNightUsesLocalDatesAcrossMidnight() {
        assertEquals(new Supplement(0, 300), times.at(at.minusMillis(1)));
        assertEquals(new Supplement(200, 300), times.at(at));
        assertEquals(new Supplement(200, 0), times.at(at.plusSeconds(7200)));
        assertEquals(new Supplement(200, 0), times.at(at.plusSeconds(28800).minusMillis(1)));
        assertEquals(new Supplement(0, 0), times.at(at.plusSeconds(28800)));
        var evening = new Schedule(20, 23, 100L, List.of(), 0L);
        assertEquals(100, evening.at(at).nightFen());
        assertEquals(0, evening.at(at.plusSeconds(3600)).nightFen());
    }

    @Test
    void scheduledRateAndItsSupplementsRemainFixedAfterWithdrawal() {
        Policy published = publish(proposal);
        assertEquals(2, published.ruleVersion());
        assertEquals(1, pricing.rules("XIAN", 0, 20).size());
        assertEquals(1500, pricing.quote(2, trip).amountFen());
        setTime(at);
        Document quote = pricing.quote(2, trip);
        assertEquals(2, quote.ruleVersion());
        assertEquals(2100, quote.amountFen());
        assertEquals(1600, quote.baseFen());
        assertEquals(200, quote.nightFen());
        assertEquals(300, quote.holidayFen());
        policies.change(published.id(), WITHDRAW, 8);
        setTime(at.plusSeconds(86400));
        assertEquals(1500, pricing.quote(2, trip).amountFen());
        when(peers.order(43)).thenReturn(new Peers.Order(43L, 2L, 10L, "FINISHED", quote.id(), "XIAN"));
        when(peers.measurement(43)).thenReturn(new Peers.Route("route", "XIAN", 7000L, 1200L, "actual"));
        Document bill = pricing.settle(43, null);
        assertEquals(2600, bill.amountFen());
        assertEquals(2, bill.ruleVersion());
        assertEquals(quote.baseFen(), bill.baseFen());
        assertEquals(quote.nightFen(), bill.nightFen());
        assertEquals(quote.holidayFen(), bill.holidayFen());
        assertEquals(bill, pricing.settle(43, null));
        assertEquals(1, policies.list("XIAN", "STANDARD", 0).size());
    }

    @Test
    void simulationUsesSameAlgorithmAndNeverWritesRatesOrQuotes() {
        Trial trial = new Trial(proposal, at, 5000L, 600L);
        Comparison result = policies.simulate(trial);
        assertEquals(1500, result.current().amountFen());
        assertEquals(2100, result.proposed().amountFen());
        assertEquals(600, result.changeFen());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM pricing_quote", Integer.class));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM pricing_policy", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM pricing_rule", Integer.class));
        publish(proposal);
        setTime(at);
        assertEquals(result.proposed().amountFen(), pricing.quote(2, trip).amountFen());
    }

    @Test
    void workflowRequiresApprovedImmutableDraftAndGuardsDirectPublish() throws Exception {
        String path = "/api/pricing/policies";
        String body = json.writeValueAsString(proposal);
        http.perform(post(path).contentType("application/json").content(body).header("Authorization", "Bearer rider"))
            .andExpect(status().isForbidden());
        var response = http
            .perform(post(path).contentType("application/json").content(body).header("Authorization", "Bearer author"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("DRAFT")).andReturn();
        String uri = path + "/" + json.readTree(response.getResponse().getContentAsString()).get("id").asText();
        http.perform(post(uri + "/PUBLISH").header("Authorization", "Bearer author")).andExpect(status().isConflict());
        http.perform(post(uri + "/APPROVE").header("Authorization", "Bearer author")).andExpect(status().isForbidden());
        http.perform(post(uri + "/APPROVE").header("Authorization", "Bearer reviewer")).andExpect(status().isOk())
            .andExpect(jsonPath("$.approvedBy").value(8));
        http.perform(post(uri + "/PUBLISH").header("Authorization", "Bearer author")).andExpect(status().isOk())
            .andExpect(jsonPath("$.ruleVersion").value(2));
        http.perform(post(uri + "/PUBLISH").header("Authorization", "Bearer author")).andExpect(status().isConflict());
        assertEquals(409, assertThrows(PricingError.class, () -> pricing.publish(rate)).status);
    }

    @Test
    void invalidSchedulesAndPublishingAfterDeadlineAreRejected() throws Exception {
        var bad = new Draft(rate, new Schedule(22, 22, 1L, List.of(), 0L), at);
        assertEquals(400, assertThrows(PricingError.class, () -> policies.draft(bad, 7)).status);
        badHoliday();
        var badHour = new Draft(rate, new Schedule(24, 5, 1L, List.of(), 0L), at);
        http.perform(post("/api/pricing/policies").contentType("application/json")
            .content(json.writeValueAsString(badHour)).header("Authorization", "Bearer author"))
            .andExpect(status().isBadRequest());
        var id = policies.draft(proposal, 7).id();
        policies.change(id, APPROVE, 8);
        setTime(at.plusSeconds(1));
        assertEquals(409, assertThrows(PricingError.class, () -> policies.change(id, PUBLISH, 7)).status);
        assertEquals(1500, pricing.quote(2, trip).amountFen());
    }

    private void badHoliday() {
        var missing = new Draft(rate, new Schedule(20, 5, 0L, List.of(), 300L), at);
        assertEquals(400, assertThrows(PricingError.class, () -> policies.draft(missing, 7)).status);
    }
}
