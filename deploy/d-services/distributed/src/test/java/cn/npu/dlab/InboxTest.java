package cn.npu.dlab;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class InboxTest {
    final ObjectMapper mapper = new ObjectMapper();
    final DriverManagerDataSource source =
        new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
    final JdbcTemplate db = new JdbcTemplate(source);
    final Inbox inbox = new Inbox(db, mapper);

    @BeforeEach
    void create() {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(source);
    }

    byte[] fact(String event, String refund, long amount) throws Exception {
        return mapper.writeValueAsBytes(new Inbox.Fact(event, refund == null ? Inbox.PAYMENT : Inbox.REFUND, 1L, "p1",
            refund, amount, "2026-12-13T00:00:00Z"));
    }

    @Test
    void reorderedRefundWaitsForPaymentAcknowledgementAcrossConsumerRestarts() throws Exception {
        inbox.receive(fact("e2", "r1", 300));
        assertTrue(inbox.ready().isEmpty());
        var restarted = new Inbox(new JdbcTemplate(source), mapper);
        restarted.receive(fact("e1", null, 2000));
        assertEquals("e1", restarted.ready().get(0).id());
        assertTrue(restarted.claim("e1"));
        assertTrue(inbox.ready().isEmpty());
        db.update("UPDATE d_inbox SET next_try=CURRENT_TIMESTAMP(3) WHERE event_id='e1'");
        assertTrue(inbox.claim("e1"));
        inbox.sent("e1");
        assertEquals("e2", restarted.ready().get(0).id());
        restarted.sent("e2");
        restarted.receive(fact("e2", "r1", 300));
        assertTrue(restarted.ready().isEmpty());
    }

    @Test
    void idempotentAtBothEventAndBusinessLevel() throws Exception {
        inbox.receive(fact("e1", null, 2000));
        inbox.receive(fact("e1", null, 2000));
        inbox.receive(fact("e2", null, 2000));
        assertThrows(IllegalArgumentException.class, () -> inbox.receive(fact("e1", "r1", 300)));
        assertThrows(IllegalArgumentException.class, () -> inbox.receive(fact("e3", null, 1999)));
        assertEquals(1, inbox.ready().size());
    }

    @Test
    void concurrentReplicasReceiveManyCopiesButClaimOneDelivery() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            var tasks = IntStream.range(0, 32).<Callable<Boolean>>mapToObj(i -> () -> {
                var replica = new Inbox(new JdbcTemplate(source), mapper);
                replica.receive(fact("same", null, 2000));
                return replica.claim("same");
            }).toList();
            int accepted = 0;
            for (var answer : pool.invokeAll(tasks)) {
                if (answer.get()) {
                    accepted++;
                }
            }
            assertEquals(1, accepted);
            assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM d_inbox", Integer.class));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void malformedLimitsKeepLastValidConfigAndDeletionResetsToDefault() {
        assertEquals(10, Directory.parsedLimit("10", 30));
        for (String invalid : List.of("0", "-5", "99999", "broken")) {
            assertEquals(10, Directory.parsedLimit(invalid, 10));
        }
        assertEquals(30, Directory.parsedLimit(null, 10));
    }

    @Test
    void internalPathsDoNotAcceptUntrustedCalls() throws Exception {
        var broker = mock(Broker.class);
        var traffic = mock(Traffic.class);
        var bridge = new Bridge(null, "test-token", null, traffic, broker, inbox, mapper);
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> bridge.route("wrong"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> bridge.publish("wrong", null));
        verifyNoInteractions(traffic, broker);
    }
}
