package cn.npu.payment;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PaymentDocumentsTest extends FundsTestSupport {
    private static final String BASE = "/api/finance/orders/41/";

    @BeforeEach
    void identities() {
        when(peers.identity("admin")).thenReturn(admin);
        when(peers.identity("passenger")).thenReturn(passenger);
        when(peers.identity("other")).thenReturn(new Peers.Actor(12, "PASSENGER"));
        when(peers.identity("driver")).thenReturn(new Peers.Actor(driver, "DRIVER"));
    }

    private ResultActions read(String role, String url) throws Exception {
        return api.perform(get(url).header("Authorization", role));
    }

    @Test
    void recoveryIdentifiesOnlyTheRequestedAttemptAndDoesNotLeakOtherKeys() throws Exception {
        pay("old", "WECHAT", "FAILURE");
        var pending = pay("current", "WECHAT", "UNKNOWN");
        String path = BASE + "payment-attempts?requestKey=current";
        read("passenger", path).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
            .andExpect(
                jsonPath("$[?(@.originalAttempt == 1)].id").value(org.hamcrest.Matchers.contains(pending.get("id"))))
            .andExpect(jsonPath("$[*].requestKey").doesNotExist());
        read("passenger", BASE + "payment-attempts?requestKey=lost")
            .andExpect(jsonPath("$[?(@.originalAttempt == 1)]").isEmpty());
        read("other", path).andExpect(jsonPath("$").isEmpty());
        read("admin", path).andExpect(status().isForbidden());
    }

    @Test
    void onlyPayerCanReadReceiptAfterCreditOnTheCorrectOrder() throws Exception {
        var failed = pay("failed", "ALIPAY", "FAILURE");
        read("passenger", BASE + "payments/" + failed.get("id") + "/receipt").andExpect(status().isNotFound());
        String id = (String)pay("pending", "ALIPAY", "UNKNOWN").get("id");
        String receipt = BASE + "payments/" + id + "/receipt";
        read("passenger", receipt).andExpect(status().isNotFound());
        funds.resolvePayment(id, true);
        read("passenger", receipt).andExpect(status().isOk()).andExpect(jsonPath("$.paidAt").isNotEmpty())
            .andExpect(jsonPath("$.status").value("SUCCESS")).andExpect(jsonPath("$.amountFen").value(2000))
            .andExpect(jsonPath("$.billId").value("b1")).andExpect(jsonPath("$.requestKey").doesNotExist())
            .andExpect(jsonPath("$.driverId").doesNotExist());
        read("passenger", receipt.replace("/41/", "/42/")).andExpect(status().isNotFound());
        read("other", receipt).andExpect(status().isNotFound());
        read("driver", receipt).andExpect(status().isForbidden());
    }

    @Test
    void preservesEveryDigitOfLargeOrderNumbersInBrowserResponses() throws Exception {
        long large = 9007199254740993L;
        var result = funds.pay(passenger, large, new Peers.Order(large, passenger.id(), driver, "PAYMENT_REQUESTED"),
            new Peers.Bill("large", large, passenger.id(), 2000), new Requests.Payment("key", "ALIPAY", "SUCCESS"));
        String base = "/api/finance/orders/" + large + "/";
        read("passenger", base + "payment-attempts").andExpect(jsonPath("$[0].orderId").value(Long.toString(large)));
        read("passenger", base + "payments/" + result.get("id") + "/receipt")
            .andExpect(jsonPath("$.orderId").value(Long.toString(large)));
    }

    private void quota(long paid, long refunded, long processing, long remaining) throws Exception {
        read("admin", BASE + "refund-quota").andExpect(status().isOk()).andExpect(jsonPath("$.paidFen").value(paid))
            .andExpect(jsonPath("$.refundedFen").value(refunded))
            .andExpect(jsonPath("$.processingFen").value(processing))
            .andExpect(jsonPath("$.remainingFen").value(remaining));
    }

    @Test
    void refundQuotaReservesPendingAmountsAndReleasesRejectedOnes() throws Exception {
        read("passenger", BASE + "refund-quota").andExpect(status().isForbidden());
        quota(0, 0, 0, 0);
        pay("ok", "WECHAT", "SUCCESS");
        quota(2000, 0, 0, 2000);
        var first = funds.refund(orderId, admin, refund("part", 301));
        funds.resolveRefund((String)first.get("id"), true);
        var second = funds.refund(orderId, admin, refund("pending", 200));
        quota(2000, 301, 200, 1499);
        assertThrows(ResponseStatusException.class, () -> funds.refund(orderId, admin, refund("excess", 1500)));
        funds.resolveRefund((String)second.get("id"), false);
        quota(2000, 301, 0, 1699);
    }
}
