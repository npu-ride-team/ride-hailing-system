package cn.npu.payment;

import java.time.Instant;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ChannelCallbackTest extends FundsTestSupport {
    private static final String SECRET = UUID.randomUUID().toString();
    private static final String URL = "/api/finance/channel/callback";

    @DynamicPropertySource
    static void channelKey(DynamicPropertyRegistry registry) {
        registry.add("D_CALLBACK_SECRET", () -> SECRET);
    }

    private String notice(String kind, String id, long amount, String status) {
        return """
            {"kind":"%s","referenceId":"%s","orderId":41,"channel":"ALIPAY","amountFen":%d,"status":"%s"}
            """.formatted(kind, id, amount, status);
    }

    private MockHttpServletRequestBuilder signed(String event, String body, long offsetSeconds) throws Exception {
        long timestamp = Instant.now().getEpochSecond() + offsetSeconds;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(UTF_8), "HmacSHA256"));
        String signature =
            HexFormat.of().formatHex(mac.doFinal((timestamp + "." + event + "." + body).getBytes(UTF_8)));
        return post(URL).contentType("application/json").content(body.getBytes(UTF_8))
            .header("X-Callback-Timestamp", timestamp).header("X-Callback-Id", event)
            .header("X-Callback-Signature", signature);
    }

    private ResultActions deliver(String event, String body) throws Exception {
        return api.perform(signed(event, body, 0));
    }

    @Test
    void onlyAuthenticFreshUnambiguousPayloadsCanChangeAnUnknownPayment() throws Exception {
        String id = (String)pay("p", "ALIPAY", "UNKNOWN").get("id");
        String body = notice("PAYMENT", id, 2000, "SUCCESS");
        api.perform(post(URL).contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        api.perform(signed("e", body, 0).content(body.trim())).andExpect(status().isUnauthorized());
        api.perform(signed("e", body, -600)).andExpect(status().isUnauthorized());
        api.perform(signed("e", body, 600)).andExpect(status().isUnauthorized());
        deliver("e", body + "{}").andExpect(status().isBadRequest());
        deliver("e", body.replace("2000", "2000.5")).andExpect(status().isBadRequest());
        deliver("e", body.replace("2000", "\"2000\"")).andExpect(status().isBadRequest());
        deliver("e", body.replace("{", "{\"amountFen\":1,")).andExpect(status().isBadRequest());
        deliver("e", body.replace("ALIPAY", "BALANCE")).andExpect(status().isBadRequest());
        assertEquals("UNKNOWN", funds.payment(id).get("status"));
        assertEquals(0, store.count("SELECT COUNT(*) FROM channel_callbacks"));
        assertEquals(0, balance(driver));
    }

    @Test
    void invalidDeliveriesRollBackAndDuplicateOrConflictingReceiptsNeverRebook() throws Exception {
        String id = (String)pay("p", "ALIPAY", "UNKNOWN").get("id");
        String body = notice("PAYMENT", id, 2000, "SUCCESS");
        deliver("e", notice("PAYMENT", id, 1, "SUCCESS")).andExpect(status().isConflict());
        deliver("e", body.replace("ALIPAY", "WECHAT")).andExpect(status().isConflict());
        deliver("e", body.replace(":41,", ":42,")).andExpect(status().isConflict());
        deliver("e", body).andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(false));
        api.perform(signed("e", body, 5)).andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(true));
        api.perform(signed("e", body, -600)).andExpect(status().isUnauthorized());
        deliver("e", body.trim()).andExpect(status().isConflict());
        deliver("other", notice("PAYMENT", id, 2000, "FAILED")).andExpect(status().isConflict());
        assertEquals("SUCCESS", funds.payment(id).get("status"));
        assertEquals(2000, balance(driver));
        assertEquals(1, store.count("SELECT COUNT(*) FROM channel_callbacks"));
        assertEquals(1, store.count("SELECT COUNT(*) FROM fund_events"));
    }

    @Test
    void channelMayNeverConfirmAnInternalBalanceCharge() throws Exception {
        wallets.topup(admin.id(), new Requests.Topup("top", passenger.id(), 2000, "test"));
        String id = (String)pay("p", "BALANCE", "UNKNOWN").get("id");
        deliver("e", notice("PAYMENT", id, 2000, "SUCCESS")).andExpect(status().isConflict());
        var job = new ChannelFollowup(store, peers, funds);
        job.poll();
        verifyNoInteractions(peers);
        assertEquals("UNKNOWN", funds.payment(id).get("status"));
        assertEquals(0, balance(driver));
        funds.resolvePayment(id, true, "ADMIN", admin.id());
        funds.refund(orderId, admin, refund("balance", 300));
        job.poll();
        verifyNoInteractions(peers);
        assertEquals(1700, balance(driver));
    }

    @Test
    void pollingRequiresExactReceiptAndNeverAppliesAnotherRefund() {
        String id = (String)pay("p", "ALIPAY", "UNKNOWN").get("id");
        var job = new ChannelFollowup(store, peers, funds);
        for (var invalid : new ChannelFact[] {new ChannelFact(null, null, 0, null, 0, "SUCCESS"),
            new ChannelFact("REFUND", id, orderId, "ALIPAY", 2000, "SUCCESS"),
            new ChannelFact("PAYMENT", id, orderId + 1, "ALIPAY", 2000, "SUCCESS"),
            new ChannelFact("PAYMENT", id, orderId, "WECHAT", 2000, "SUCCESS"),
            new ChannelFact("PAYMENT", id, orderId, "ALIPAY", 2001, "FAILED")}) {
            when(peers.channelStatus("payments", id)).thenReturn(invalid);
            job.poll();
            assertEquals("UNKNOWN", funds.payment(id).get("status"));
            assertEquals(0, balance(driver));
        }
        funds.resolvePayment(id, true, "ADMIN", admin.id());
        String a = (String)funds.refund(orderId, admin, refund("first", 300)).get("id");
        String b = (String)funds.refund(orderId, admin, refund("second", 300)).get("id");
        when(peers.channelStatus("refunds", a))
            .thenReturn(new ChannelFact("REFUND", b, orderId, "ALIPAY", 300, "SUCCESS"));
        when(peers.channelStatus("refunds", b))
            .thenReturn(new ChannelFact("REFUND", b, orderId, "ALIPAY", 2000, "FAILED"));
        job.poll();
        assertEquals(2, store.count("SELECT COUNT(*) FROM refunds WHERE status='PROCESSING'"));
        assertEquals(1400, balance(driver));
    }

    @Test
    void pollAndSignedDeliveryRaceOnlyOneIncome() throws Exception {
        String id = (String)pay("p", "ALIPAY", "UNKNOWN").get("id");
        var start = new CyclicBarrier(2);
        when(peers.channelStatus("payments", id)).thenAnswer(call -> {
            start.await(10, TimeUnit.SECONDS);
            return new ChannelFact("PAYMENT", id, orderId, "ALIPAY", 2000, "SUCCESS");
        });
        var worker = Executors.newSingleThreadExecutor();
        try {
            var check = worker.submit(new ChannelFollowup(store, peers, funds)::poll);
            start.await(10, TimeUnit.SECONDS);
            deliver("poll-race", notice("PAYMENT", id, 2000, "SUCCESS")).andExpect(status().isOk());
            check.get(15, TimeUnit.SECONDS);
            assertEquals(1, store.count("SELECT COUNT(*) FROM entries WHERE kind='INCOME'"));
            assertEquals(1, store.count("SELECT COUNT(*) FROM fund_events"));
            assertEquals(1, store.count("SELECT COUNT(*) FROM fund_audit WHERE to_status='SUCCESS'"));
            assertEquals(2000, balance(driver));
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    void refundUsesItsOwnAmountAndReturnsTheHoldOnFailure() throws Exception {
        pay("p", "ALIPAY", "SUCCESS");
        var first = funds.refund(orderId, admin, refund("refund-1", 300));
        String id = (String)first.get("id");
        deliver("r1", notice("REFUND", id, 2000, "SUCCESS")).andExpect(status().isConflict());
        deliver("r1", notice("REFUND", id, 300, "FAILED")).andExpect(status().isOk());
        assertEquals(2000, balance(driver));
        String other = (String)funds.refund(orderId, admin, refund("refund-2", 300)).get("id");
        String body = notice("REFUND", other, 300, "SUCCESS");
        deliver("r2", body).andExpect(status().isOk());
        deliver("r2", body).andExpect(jsonPath("$.duplicate").value(true));
        assertEquals(1700, balance(driver));
        assertEquals(1, store.count("SELECT COUNT(*) FROM fund_events WHERE event_type='REFUND_SUCCEEDED'"));
    }

    @Test
    void simultaneousRetriesCommitOneReceiptAndOneIncome() throws Exception {
        String id = (String)pay("p", "ALIPAY", "UNKNOWN").get("id");
        String body = notice("PAYMENT", id, 2000, "SUCCESS");
        var start = new CyclicBarrier(2);
        Callable<String> task = () -> {
            start.await(10, TimeUnit.SECONDS);
            return deliver("concurrent", body).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        };
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(task);
            var second = workers.submit(task);
            assertEquals(Set.of("{\"duplicate\":true}", "{\"duplicate\":false}"),
                Set.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)));
            assertEquals(1, store.count("SELECT COUNT(*) FROM channel_callbacks"));
            assertEquals(1, store.count("SELECT COUNT(*) FROM entries WHERE kind='INCOME'"));
            assertEquals(2000, balance(driver));
        } finally {
            workers.shutdownNow();
        }
    }
}
