package cn.npu.payment;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static cn.npu.payment.Store.number;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=${TEST_PAYMENT_DB_URL:jdbc:h2:mem:funds;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_PAYMENT_DB_USER:sa}","spring.datasource.password=${TEST_PAYMENT_DB_PASSWORD:}",
    "internal.token=local-test","outbox.delay=3600000"})
@AutoConfigureMockMvc
class FundsTest {
    @Autowired MockMvc api;
    @Autowired Funds funds;
    @Autowired Store store;
    @Autowired Wallets wallets;
    @Autowired Outbox outbox;
    @Autowired TransactionTemplate transactions;
    @Autowired Migrations migrations;
    @MockBean Peers peers;
    final Peers.Actor passenger=new Peers.Actor(11,"PASSENGER"), admin=new Peers.Actor(21,"ADMIN");
    final long driver=31,orderId=41;
    final Peers.Order order=new Peers.Order(orderId,11,driver,"PAYMENT_REQUESTED");
    final Peers.Bill bill=new Peers.Bill("b1",orderId,11,2000);

    @BeforeEach void clean(){
        // Only the explicitly isolated test schema is accepted.
        String url=Objects.toString(System.getenv("TEST_PAYMENT_DB_URL"),"");
        if(!url.isEmpty() && !url.matches("jdbc:mysql://[^/]+/(?:[a-zA-Z0-9_]*test[a-zA-Z0-9_]*)(?:\\?.*)?"))
            throw new IllegalArgumentException("A disposable MySQL schema containing 'test' is required");
        for(String table:List.of("fund_events","refunds","payments","order_locks","withdrawals","entries","topups","wallets"))
            store.db.update("DELETE FROM "+table);
    }
    Map<String,Object> pay(String key,String channel,String outcome){
        return funds.pay(passenger,orderId,order,bill,new Requests.Payment(key,channel,outcome));
    }
    Requests.Refund refund(String key,long fen){return new Requests.Refund(key,fen,"fare correction","unit-test");}
    long balance(long owner){return number(wallets.wallet(owner),"balanceFen");}

    @Test void refundReservesTheAmountAndReleasesOnFailure(){
        pay("pay","ALIPAY","SUCCESS");
        String id=(String)funds.refund(orderId,admin,refund("refund",1500)).get("id");
        assertEquals(500,balance(driver));
        assertThrows(ResponseStatusException.class,()->funds.refund(orderId,admin,refund("other",501)));
        funds.resolveRefund(id,false);
        funds.resolveRefund(id,false);
        assertEquals(2000,balance(driver));
        assertTrue(wallets.differences().isEmpty());
    }
    @Test void resolvedRefundRemainsReconciledAfterDuplicateRequest(){
        pay("pay","ALIPAY","SUCCESS");
        var r=refund("key1",300);
        String id=(String)funds.refund(orderId,admin,r).get("id");
        funds.resolveRefund(id,true);
        assertEquals("SUCCESS",funds.refund(orderId,admin,r).get("status"));
        assertThrows(ResponseStatusException.class,()->funds.refund(orderId,admin,refund("key1",200)));
        assertEquals(1700,balance(driver));
        assertEquals(1700L,wallets.summary(driver,LocalDate.now(ZoneId.of("Asia/Shanghai"))).get("netIncomeFen"));
        store.db.update("UPDATE wallets SET balance_fen=balance_fen+100 WHERE owner_id=?",driver);
        assertEquals(100,number(wallets.differences().get(0),"differenceFen"));
    }
    @Test void unknownBalanceAttemptReservesOnceThenReleasesOrConfirms(){
        wallets.topup(admin.id(),new Requests.Topup("top",11,2000,"unit-test"));
        var id=(String)pay("first","BALANCE","UNKNOWN").get("id");
        assertEquals(0,balance(11));
        assertThrows(ResponseStatusException.class,()->pay("second","BALANCE","SUCCESS"));
        funds.resolvePayment(id,false); funds.resolvePayment(id,false);
        assertEquals(2000,balance(11));
        var second=(String)pay("second","BALANCE","UNKNOWN").get("id");
        funds.resolvePayment(second,true); funds.resolvePayment(second,true);
        assertEquals(0,balance(11)); assertEquals(2000,balance(driver));
        var refund=(String)funds.refund(orderId,admin,refund("r",300)).get("id");
        funds.resolveRefund(refund,true);
        assertEquals(300,balance(11)); assertEquals(1700,balance(driver));
    }
    @Test void simultaneousPaymentsWithDifferentKeysCannotDoubleCredit() throws Exception {
        race(()->pay("p1","WECHAT","SUCCESS"),()->pay("p2","WECHAT","SUCCESS"));
        assertEquals(1,store.count("SELECT COUNT(*) FROM payments"));
        assertEquals(1,store.count("SELECT COUNT(*) FROM entries"));
        assertEquals(2000,balance(driver));
    }
    @Test void withdrawalAndRefundCompeteForOneAvailableBalance() throws Exception{
        pay("pay","WECHAT","SUCCESS"); wallets.account(driver,"demo");
        var w=new Requests.Withdrawal("w",1500,"demo","test");
        race(()->wallets.withdraw(driver,w),()->funds.refund(orderId,admin,refund("r",1500)));
        assertEquals(500,balance(driver)); assertTrue(wallets.differences().isEmpty());
    }
    @Test void wrongBoundAccountAndDifferentPaymentParametersFail(){
        pay("pay","WECHAT","SUCCESS");
        assertThrows(ResponseStatusException.class,()->pay("pay","ALIPAY","SUCCESS"));
        wallets.account(driver,"bound");
        assertThrows(ResponseStatusException.class,()->wallets.withdraw(driver,new Requests.Withdrawal("w",100,"other","test")));
        String id=(String)wallets.withdraw(driver,new Requests.Withdrawal("w",100,"bound","test")).get("id");
        wallets.review(id,false,admin.id()); wallets.review(id,false,admin.id());
        assertEquals(2000,balance(driver));
    }
    @Test void failedDeliveryCanReplayWithoutWritingASecondIncome(){
        pay("pay","ALIPAY","SUCCESS");
        doThrow(new IllegalStateException("unavailable")).doNothing().when(peers).publish(any());
        outbox.deliver();
        var row=store.one("SELECT * FROM fund_events");
        assertEquals("READY",row.get("state")); assertEquals(1,number(row,"attempts"));
        outbox.replay((String)row.get("eventId")); outbox.deliver();
        assertEquals("SENT",store.one("SELECT * FROM fund_events").get("state"));
        assertEquals(1,store.count("SELECT COUNT(*) FROM entries"));
    }
    @Test void twoWorkersCanDeliverDifferentEventsWhileOneReceiverStalls() throws Exception {
        pay("pay","ALIPAY","SUCCESS");
        String paymentEvent = (String)store.one("SELECT event_id FROM fund_events").get("eventId");
        var stalled = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            Outbox.Event event = invocation.getArgument(0);
            if (event.eventId().equals(paymentEvent)) {
                stalled.countDown();
                assertTrue(release.await(15, TimeUnit.SECONDS));
            }
            return null;
        }).when(peers).publish(any());
        var secondWorker = new Outbox(store, peers, transactions, migrations, 30);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var first = pool.submit(outbox::deliver);
            assertTrue(stalled.await(10, TimeUnit.SECONDS));
            assertEquals(1L, outbox.operations().get("inFlight"));
            assertEquals(409, assertThrows(ResponseStatusException.class, () -> outbox.replay(paymentEvent))
                    .getStatus().value());
            funds.resolveRefund((String)funds.refund(orderId,admin,refund("r",300)).get("id"),true);
            secondWorker.deliver();
            assertEquals(1L, outbox.operations().get("sent"));
            release.countDown();
            first.get(10, TimeUnit.SECONDS);
            verify(peers,times(2)).publish(any());
            assertEquals(2L, outbox.operations().get("sent"));
            assertEquals(1700,balance(driver));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void expiredLeaseCannotAcknowledgeOrFailItsReplacementsDelivery(boolean lateFailure) throws Exception {
        pay("pay","WECHAT","SUCCESS");
        var firstStarted = new CountDownLatch(1);
        var firstReturns = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var secondReturns = new CountDownLatch(1);
        var deliveries = new AtomicInteger();
        doAnswer(invocation -> {
            if (deliveries.getAndIncrement() == 0) {
                firstStarted.countDown();
                assertTrue(firstReturns.await(20, TimeUnit.SECONDS));
                if (lateFailure) throw new IllegalStateException("lost acknowledgement");
            } else {
                secondStarted.countDown();
                assertTrue(secondReturns.await(20, TimeUnit.SECONDS));
            }
            return null;
        }).when(peers).publish(any());
        var secondWorker = new Outbox(store, peers, transactions, migrations, 30);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(outbox::deliver);
            assertTrue(firstStarted.await(10, TimeUnit.SECONDS));
            // Move the lease's deadline into the past to model a lost worker without wall-clock sleeps.
            store.db.update("UPDATE fund_events SET next_attempt=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3))");
            var second = pool.submit(secondWorker::deliver);
            assertTrue(secondStarted.await(10, TimeUnit.SECONDS));
            firstReturns.countDown();
            first.get(10, TimeUnit.SECONDS);
            assertEquals(1L, outbox.operations().get("inFlight"));
            assertEquals(0L, outbox.operations().get("sent"));
            secondReturns.countDown();
            second.get(10, TimeUnit.SECONDS);
            assertEquals(1L, outbox.operations().get("sent"));
            assertEquals(1L, store.count("SELECT attempts FROM fund_events"));
            var sent = org.mockito.ArgumentCaptor.forClass(Outbox.Event.class);
            verify(peers,times(2)).publish(sent.capture());
            assertEquals(sent.getAllValues().get(0),sent.getAllValues().get(1));
            assertEquals(1L, store.count("SELECT COUNT(*) FROM entries"));
        } finally {
            firstReturns.countDown();
            secondReturns.countDown();
            pool.shutdownNow();
        }
    }

    @Test void failedDeliveriesBackOffAndEventuallyRequireReplay() {
        pay("pay","ALIPAY","SUCCESS");
        doThrow(new IllegalStateException("receiver unavailable")).when(peers).publish(any());
        for (int failures=1; failures<=8; failures++) {
            store.db.update("UPDATE fund_events SET next_attempt=CURRENT_TIMESTAMP(3)");
            var before = store.db.queryForObject("SELECT CURRENT_TIMESTAMP(3)",java.sql.Timestamp.class);
            outbox.deliver();
            var after = store.db.queryForObject("SELECT CURRENT_TIMESTAMP(3)",java.sql.Timestamp.class);
            var next = store.db.queryForObject("SELECT next_attempt FROM fund_events",java.sql.Timestamp.class);
            long maxMs = 1000L << Math.min(failures,6);
            assertTrue(next.getTime() >= before.getTime()+maxMs/2);
            assertTrue(next.getTime() <= after.getTime()+maxMs);
            assertEquals(failures,store.count("SELECT attempts FROM fund_events"));
        }
        assertEquals(1L,outbox.operations().get("dead"));
        String event = (String)store.one("SELECT event_id FROM fund_events").get("eventId");
        doNothing().when(peers).publish(any());
        outbox.replay(event);
        outbox.deliver();
        assertEquals(1L,outbox.operations().get("sent"));
    }
    @Test void httpPreventsHeaderSpoofingAndCrossUserReads() throws Exception {
        pay("pay","WECHAT","SUCCESS");
        when(peers.identity("Bearer other")).thenReturn(new Peers.Actor(99,"PASSENGER"));
        api.perform(get("/api/finance/orders/41/payments").header("X-Role","ADMIN"))
            .andExpect(status().isUnauthorized());
        api.perform(get("/api/finance/orders/41/payments").header("Authorization","Bearer other"))
            .andExpect(status().isForbidden());
        api.perform(get("/api/finance/operations").header("Authorization","Bearer other").header("X-Request-Id","fund-test-42"))
            .andExpect(status().isForbidden()).andExpect(header().string("X-Request-Id","fund-test-42"));
    }
    @Test void httpRejectsFractionalFenAndClientChosenPaymentAmount() throws Exception {
        String bearer="Bearer valid";
        api.perform(post("/api/finance/orders/41/refunds").header("Authorization",bearer).contentType("application/json")
            .content("{\"requestKey\":\"r\",\"amountFen\":1.5,\"reason\":\"x\",\"password\":\"p\"}"))
            .andExpect(status().isBadRequest());
        api.perform(post("/api/finance/orders/41/payments").header("Authorization",bearer).contentType("application/json")
            .content("{\"requestKey\":\"r\",\"amountFen\":5,\"channel\":\"ALIPAY\",\"outcome\":\"SUCCESS\"}"))
            .andExpect(status().isBadRequest());
    }
    @Test void automatedChannelLookupRecoversAnUnknownPaymentAndProcessingRefund(){
        String payment=(String)pay("p","ALIPAY","UNKNOWN").get("id");
        when(peers.channelStatus("payments",payment)).thenReturn("SUCCESS");
        var job=new ChannelFollowup(store,peers,funds);
        job.poll(); job.poll();
        assertEquals(2000,balance(driver));
        String refund=(String)funds.refund(orderId,admin,refund("r",300)).get("id");
        when(peers.channelStatus("refunds",refund)).thenReturn("SUCCESS");
        job.poll(); job.poll();
        assertEquals(1700,balance(driver));
        assertEquals(2,store.count("SELECT COUNT(*) FROM fund_events"));
    }
    private void race(Supplier<?> a,Supplier<?> b) throws Exception{
        var pool=Executors.newFixedThreadPool(2); var gate=new CyclicBarrier(2);
        try {
            var results=pool.invokeAll(List.<Callable<Boolean>>of(()->run(gate,a),()->run(gate,b)));
            int ok=0;
            for(var f:results) if(f.get(15,TimeUnit.SECONDS)) ok++;
            assertEquals(1,ok);
        } finally {pool.shutdownNow();}
    }
    private boolean run(CyclicBarrier gate,Supplier<?> op) throws Exception{
        gate.await(10,TimeUnit.SECONDS);
        try {op.get();return true;} catch(ResponseStatusException expected){assertEquals(409,expected.getStatus().value());return false;}
    }
}
