package cn.npu.ride;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.rh.common.time.Times;

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:wallet_ledger;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.port=1"})
@AutoConfigureMockMvc
class WalletLedgerTest extends CachedRouteFixture {
    private static final String PATH = "/api/finance/ledger";
    private static final String PASSWORD = "test-wallet-321";
    @Autowired
    MockMvc http;
    @Autowired
    JdbcTemplate db;
    @Autowired
    AuthService auth;
    @Autowired
    FinanceService finance;
    @Autowired
    PricingService pricing;
    @Autowired
    OrderService orders;

    private String token(AuthService.User user) {
        return "Bearer " + auth.login(user.username(), PASSWORD).get("token");
    }

    @Test
    void orderFilterTotalsIncludeBothPagesAndOnlyTheOwnersShare() throws Exception {
        var passenger = auth.register("ledger_rider", PASSWORD, "PASSENGER");
        var driver = auth.register("ledger_driver", PASSWORD, "DRIVER");
        var other = auth.register("ledger_other", PASSWORD, "PASSENGER");
        auth.bootstrapAdmin("ledger_admin", PASSWORD);
        var admin = auth.find(db.queryForObject("SELECT id FROM ride_users WHERE username='ledger_admin'", Long.class));
        pricing.city("XIAN", "西安", true);
        pricing.rule("XIAN", "STANDARD", BigDecimal.TEN, BigDecimal.valueOf(3), BigDecimal.valueOf(2), BigDecimal.ZERO);
        var quote = (Map<?, ?>)pricing.quote(passenger.id(), "XIAN", "STANDARD", cacheRoute(5000, 600),
            BigDecimal.valueOf(5), BigDecimal.TEN);
        String quoteId = quote.get("id").toString();
        long order = ((Number)orders.createQuoted(passenger, quoteId, "学校", "车站", quoteId).get("id")).longValue();
        db.update("UPDATE ride_orders SET driver_id=?,status='FINISHED' WHERE id=?", driver.id(), order);
        pricing.settleAndRequest(driver, order, BigDecimal.valueOf(7), BigDecimal.valueOf(20));
        finance.topup(admin, passenger.id(), BigDecimal.valueOf(40), "initial", PASSWORD);
        finance.pay(passenger, order, "balance", "BALANCE", "SUCCESS");
        finance.refund(admin, order, BigDecimal.valueOf(5), "refund", "教学退款", PASSWORD);

        String query = PATH + "?orderId=" + order + "&size=1&page=";
        String riderToken = token(passenger);
        http.perform(get(query + "1").header("Authorization", riderToken)).andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].order_id").value((int)order))
            .andExpect(jsonPath("$.items[0].kind").value("REFUND_CREDIT")).andExpect(jsonPath("$.inflow").value(5.0))
            .andExpect(jsonPath("$.outflow").value(18.0));
        http.perform(get(query + "2").header("Authorization", riderToken)).andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].kind").value("PAYMENT")).andExpect(jsonPath("$.inflow").value(5.0))
            .andExpect(jsonPath("$.outflow").value(18.0));
        http.perform(get(query + "1").header("Authorization", token(driver))).andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].reference_id", startsWith("流水 #")))
            .andExpect(jsonPath("$.items[0].kind").value("REFUND_DEBIT")).andExpect(jsonPath("$.inflow").value(14.4))
            .andExpect(jsonPath("$.outflow").value(4.0));
        http.perform(get(query + "1&ownerId=" + passenger.id()).header("Authorization", token(other)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty()).andExpect(jsonPath("$.total").value(0))
            .andExpect(jsonPath("$.inflow").value(0)).andExpect(jsonPath("$.outflow").value(0));
        http.perform(get(PATH).header("Authorization", riderToken)).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(3)).andExpect(jsonPath("$[2].kind").value("DEMO_TOPUP"));
    }

    @Test
    void datesUseShanghaiMidnightAndDirectionsFollowAvailableBalance() throws Exception {
        var user = auth.register("ledger_dates", PASSWORD, "DRIVER");
        var bearer = token(user);
        var day = LocalDate.of(2026, 4, 30);
        var start = Times.startOfDay(day);
        var end = Times.endOfDayExclusive(day);
        String insert = "INSERT INTO money_ledger(owner_id,delta,kind,reference_id,created_at) VALUES (?,?,?,?,?)";
        db.update(insert, user.id(), 100, "INCOME", "previous", Timestamp.from(start.minusMillis(1)));
        db.update(insert, user.id(), -10, "WITHDRAW_HOLD", "first", Timestamp.from(start));
        db.update(insert, user.id(), 10, "WITHDRAW_RELEASE", "first", Timestamp.from(end.minusMillis(1)));
        db.update(insert, user.id(), -40, "WITHDRAW_HOLD", "second", Timestamp.from(end));
        String query = PATH + "?page=1&from=2026-04-30&to=2026-04-30&direction=";
        http.perform(get(query + "IN").header("Authorization", bearer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.inflow").value(10.0)).andExpect(jsonPath("$.outflow").value(0.0))
            .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].kind").value("WITHDRAW_RELEASE"));
        http.perform(get(query + "OUT").header("Authorization", bearer)).andExpect(status().isOk())
            .andExpect(jsonPath("$.inflow").value(0.0)).andExpect(jsonPath("$.outflow").value(10.0))
            .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].kind").value("WITHDRAW_HOLD"));
        http.perform(get(PATH)).andExpect(status().isUnauthorized());
        for (String parameter : new String[] {"from=2026-05-01&to=2026-04-30", "to=2026-02-30", "direction=OTHER",
            "orderId=0", "size=101", "page=-1"}) {
            http.perform(get(PATH + "?" + parameter).header("Authorization", bearer))
                .andExpect(status().isBadRequest());
        }
    }
}
