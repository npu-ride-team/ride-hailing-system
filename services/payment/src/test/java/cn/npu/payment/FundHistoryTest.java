package cn.npu.payment;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FundHistoryTest extends FundsTestSupport {
    @Test
    void resolutionIsAuditedOnlyOnCommitAndDetailsAreAdminOnly() throws Exception {
        var id = (String)pay("one", "ALIPAY", "UNKNOWN").get("id");
        when(peers.identity("Bearer admin")).thenReturn(admin);
        when(peers.identity("Bearer passenger")).thenReturn(passenger);
        String action = "/api/finance/payments/" + id + "/resolve";
        for (int i = 0; i < 2; i++) {
            api.perform(post(action).header("Authorization", "Bearer admin").contentType("application/json")
                .content("{\"approved\":true,\"password\":\"test\"}")).andExpect(status().isOk());
        }
        assertThrows(ResponseStatusException.class, () -> funds.resolvePayment(id, false));
        for (String path : new String[] {"audit", "journal"}) {
            api.perform(
                get("/api/finance/" + path).param("referenceId", id).header("Authorization", "Bearer passenger"))
                .andExpect(status().isForbidden());
        }
        api.perform(get("/api/finance/audit").param("referenceId", id).header("Authorization", "Bearer admin"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].actorId").value(admin.id())).andExpect(jsonPath("$[0].source").value("ADMIN"))
            .andExpect(jsonPath("$[0].fromStatus").value("UNKNOWN"))
            .andExpect(jsonPath("$[0].toStatus").value("SUCCESS"))
            .andExpect(jsonPath("$[1].actorId").value(passenger.id()));
        api.perform(get("/api/finance/journal").param("referenceId", id).header("Authorization", "Bearer admin"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].amountFen").value(2000));
    }

    @Test
    void aRejectedDebitCannotLeaveAPhantomAuditRecord() {
        assertThrows(ResponseStatusException.class, () -> pay("insufficient", "BALANCE", "SUCCESS"));
        assertEquals(0, store.count("SELECT COUNT(*) FROM fund_audit"));
        assertEquals(0, store.count("SELECT COUNT(*) FROM payments"));
        pay("paid", "WECHAT", "SUCCESS");
        String id = (String)funds.refund(orderId, admin, refund("r", 100)).get("id");
        funds.resolveRefund(id, false);
        assertThrows(ResponseStatusException.class, () -> funds.resolveRefund(id, true));
        assertEquals(2, store.count("SELECT COUNT(*) FROM fund_audit WHERE reference_id=?", id));
        assertEquals(2000, balance(driver));
    }
}
