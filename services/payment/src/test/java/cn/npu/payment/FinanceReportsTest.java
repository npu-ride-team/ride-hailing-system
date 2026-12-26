package cn.npu.payment;

import java.sql.Timestamp;
import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FinanceReportsTest extends FundsTestSupport {
    private static final String BASE = "/api/finance/";
    private static final String AUTH = "Authorization";

    @BeforeEach
    void actors() {
        when(peers.identity("admin")).thenReturn(admin);
        when(peers.identity("passenger")).thenReturn(passenger);
        when(peers.identity("driver")).thenReturn(new Peers.Actor(driver, "DRIVER"));
        when(peers.identity("other")).thenReturn(new Peers.Actor(driver + 1, "DRIVER"));
    }

    @Test
    void businessDatesUseChinaMidnightAndExcludePendingRefunds() throws Exception {
        pay("tr1", "ALIPAY", "SUCCESS");
        var paid = funds.refund(orderId, admin, refund("approved", 300));
        funds.resolveRefund((String)paid.get("id"), true);
        funds.refund(orderId, admin, refund("pending", 400));
        store.db.update("UPDATE entries SET created_at=? WHERE kind='INCOME'",
            Timestamp.from(Instant.parse("2026-12-10T15:59:59.999Z")));
        store.db.update("UPDATE refunds SET settled_at=?", Timestamp.from(Instant.parse("2026-12-10T16:00:00Z")));
        api.perform(get(BASE + "reports/daily?end=2026-12-12&days=3").header(AUTH, "admin")).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(3)).andExpect(jsonPath("$[0].date").value("2026-12-10"))
            .andExpect(jsonPath("$[0].incomeFen").value(2000)).andExpect(jsonPath("$[0].paymentCount").value(1))
            .andExpect(jsonPath("$[0].refundedFen").value(0)).andExpect(jsonPath("$[1].incomeFen").value(0))
            .andExpect(jsonPath("$[1].refundedFen").value(300)).andExpect(jsonPath("$[1].refundCount").value(1))
            .andExpect(jsonPath("$[2].incomeFen").value(0));
        api.perform(get(BASE + "reports/daily?days=32").header(AUTH, "admin")).andExpect(status().isBadRequest());
        for (String resource : new String[] {"reports/daily", "incidents"}) {
            api.perform(get(BASE + resource).header(AUTH, "driver")).andExpect(status().isForbidden());
        }
    }

    @Test
    void timelineIsOwnerOnlyAndDoesNotRevealPayeeOrReviewerIdentity() throws Exception {
        pay("ride", "WECHAT", "SUCCESS");
        wallets.account(driver, "demo");
        String id = (String)wallets.withdraw(driver, new Requests.Withdrawal("w", 500, "demo", "pw")).get("id");
        wallets.review(id, false, admin.id());
        String path = BASE + "withdrawals/" + id + "/timeline";
        api.perform(get(path).header(AUTH, "passenger")).andExpect(status().isForbidden());
        api.perform(get(path).header(AUTH, "other")).andExpect(status().isNotFound());
        api.perform(get(path).header(AUTH, "driver")).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].toStatus").value("PENDING"))
            .andExpect(jsonPath("$[1].toStatus").value("REJECTED")).andExpect(jsonPath("$[1].source").value("ADMIN"))
            .andExpect(jsonPath("$[1].actorId").doesNotExist()).andExpect(jsonPath("$[1].accountLabel").doesNotExist());
    }

    @Test
    void incidentSearchLinksDifferencesAndReplaysOnlyTheNotification() throws Exception {
        pay("paid", "WECHAT", "SUCCESS");
        var eventId = store.one("SELECT event_id FROM fund_events").get("eventId");
        store.db.update("UPDATE fund_events SET state='DEAD',attempts=8");
        store.db.update("UPDATE entries SET delta_fen=2100 WHERE kind='INCOME'");
        api.perform(get(BASE + "incidents?orderId=42").header(AUTH, "admin")).andExpect(status().isOk())
            .andExpect(jsonPath("$.records.length()").value(0)).andExpect(jsonPath("$.differences.count").value(0));
        api.perform(get(BASE + "incidents?orderId=41").header(AUTH, "admin")).andExpect(status().isOk())
            .andExpect(jsonPath("$.records[0].referenceId").value(eventId))
            .andExpect(jsonPath("$.records[0].status").value("DEAD"))
            .andExpect(jsonPath("$.differences.items[0].differenceFen").value(100));
        api.perform(post(BASE + "outbox/" + eventId + "/replay").header(AUTH, "admin").contentType("application/json")
            .content("{\"password\":\"verify\"}")).andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("READY"));
        verify(peers).reauth("admin", "verify");
        assertEquals(2000, balance(driver));
        assertEquals(1, store.count("SELECT COUNT(*) FROM fund_events"));
        assertEquals(1, store.count("SELECT COUNT(*) FROM fund_audit WHERE operation='REPLAY'"));
    }

    @Test
    void unknownPaymentsRemainSearchableWithoutFalselyFlaggingFreshDelivery() throws Exception {
        String id = (String)pay("lost", "WECHAT", "UNKNOWN").get("id");
        api.perform(get(BASE + "incidents").header(AUTH, "admin")).andExpect(status().isOk())
            .andExpect(jsonPath("$.records[0].status").value("UNKNOWN"));
        funds.resolvePayment(id, true);
        api.perform(get(BASE + "incidents").header(AUTH, "admin")).andExpect(status().isOk())
            .andExpect(jsonPath("$.records.length()").value(0));
    }
}
