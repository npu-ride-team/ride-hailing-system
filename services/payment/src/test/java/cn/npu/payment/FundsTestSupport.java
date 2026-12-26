package cn.npu.payment;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.npu.payment.Store.number;

@SpringBootTest(properties = {
    "spring.datasource.url=${TEST_PAYMENT_DB_URL:jdbc:h2:mem:funds;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1}",
    "spring.datasource.username=${TEST_PAYMENT_DB_USER:sa}", "spring.datasource.password=${TEST_PAYMENT_DB_PASSWORD:}",
    "internal.token=local-test", "outbox.delay=3600000", "funds.payout-delay-ms=3600000"})
@AutoConfigureMockMvc
abstract class FundsTestSupport {
    @Autowired
    MockMvc api;
    @Autowired
    Funds funds;
    @Autowired
    Store store;
    @Autowired
    Wallets wallets;
    @Autowired
    Outbox outbox;
    @Autowired
    TransactionTemplate transactions;
    @Autowired
    Migrations migrations;
    @MockitoBean
    Peers peers;
    final Peers.Actor passenger = new Peers.Actor(11, "PASSENGER"), admin = new Peers.Actor(21, "ADMIN");
    final long driver = 31, orderId = 41;
    final Peers.Order order = new Peers.Order(orderId, 11, driver, "PAYMENT_REQUESTED");
    final Peers.Bill bill = new Peers.Bill("b1", orderId, 11, 2000);

    @BeforeEach
    void clean() {
        // Only the explicitly isolated test schema is accepted.
        String url = Objects.toString(System.getenv("TEST_PAYMENT_DB_URL"), "");
        if (!url.isEmpty() && !url.matches("jdbc:mysql://[^/]+/(?:[a-zA-Z0-9_]*test[a-zA-Z0-9_]*)(?:\\?.*)?")) {
            throw new IllegalArgumentException("A disposable MySQL schema containing 'test' is required");
        }
        for (String table : List.of("channel_callbacks", "fund_audit", "payout_sagas", "fund_holds", "fund_journal",
            "fund_events", "refunds", "payments", "order_locks", "withdrawals", "entries", "topups", "wallets")) {
            store.db.update("DELETE FROM " + table);
        }
    }

    Map<String, Object> pay(String key, String channel, String outcome) {
        return funds.pay(passenger, orderId, order, bill, new Requests.Payment(key, channel, outcome));
    }

    Requests.Refund refund(String key, long fen) {
        return new Requests.Refund(key, fen, "fare correction", "unit-test");
    }

    long balance(long owner) {
        return number(wallets.wallet(owner), "balanceFen");
    }
}
