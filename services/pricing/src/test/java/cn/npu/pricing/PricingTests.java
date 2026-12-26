package cn.npu.pricing;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static cn.npu.pricing.Fares.City;
import static cn.npu.pricing.Fares.Document;
import static cn.npu.pricing.Fares.Fee;
import static cn.npu.pricing.Fares.QuoteInput;
import static cn.npu.pricing.Fares.RateInput;
import static cn.npu.pricing.Fares.Rule;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {"d.internal-token=test-secret",
    "spring.datasource.url=jdbc:h2:mem:pricing;MODE=MySQL;DB_CLOSE_DELAY=-1"})
class PricingTests {
    @Autowired
    Pricing pricing;
    @Autowired
    JdbcTemplate db;
    @MockitoBean
    Peers peers;
    final Peers.Identity driver = new Peers.Identity(10L, "DRIVER");

    @BeforeEach
    void setup() {
        for (String table : new String[] {"pricing_city_stop_check", "pricing_booking_guard", "pricing_order_binding",
            "pricing_bill", "pricing_quote", "pricing_rule", "pricing_city"}) {
            db.update("DELETE FROM " + table);
        }
        pricing.updateCity(new City("XIAN", "西安", true));
        pricing.publish(new RateInput("XIAN", "STANDARD", 1000L, 3000L, 200L, 10L));
        when(peers.route("route-1")).thenReturn(new Peers.Route("route-1", "XIAN", 5000L, 600L, null));
    }

    Document orderReady() {
        var quote = pricing.quote(2L, new QuoteInput("XIAN", "STANDARD", "route-1"));
        when(peers.order(43L)).thenReturn(new Peers.Order(43L, 2L, 10L, "PAYMENT_REQUESTED", quote.id(), "XIAN"));
        when(peers.measurement(43L)).thenReturn(new Peers.Route("route-1", "XIAN", 7000L, 1200L, "sample-v1"));
        return quote;
    }

    @Test
    void quotesAndBillsKeepOriginalRateAndMeasuredBreakdown() {
        var quote = orderReady();
        assertEquals(1500L, quote.amountFen());
        pricing.publish(new RateInput("XIAN", "STANDARD", 9000L, 0L, 900L, 100L));
        var bill = pricing.settle(43L, driver);
        assertEquals(2000L, bill.amountFen());
        assertEquals(800L, bill.distanceFen());
        assertEquals(200L, bill.timeFen());
        assertEquals(1, bill.ruleVersion());
        assertEquals("sample-v1", bill.measurementRef());
        assertEquals(bill, pricing.settle(43L, driver));
        assertEquals(bill, pricing.visibleBill(43L, new Peers.Identity(2L, "PASSENGER")));
    }

    @Test
    void roundingKeepsComponentsAndLegacyTotalConsistent() {
        Rule r = new Rule("id", "XIAN", "STANDARD", 1, 1000, 0, 1, 1);
        assertEquals(new Fee(1000, 0, 1, 1001), r.calculate(400, 24));
        assertEquals(new Fee(1000, 1, 0, 1001), r.calculate(500, 0));
    }

    @Test
    void upstreamFailuresReleaseDatabaseCapacityAndNeverCreateFallbackCharges() {
        when(peers.route("failed")).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            throw new PricingError(503, "route unavailable");
        });
        assertThrows(PricingError.class, () -> pricing.quote(2L, new QuoteInput("XIAN", "STANDARD", "failed")));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM pricing_quote", Integer.class));

        orderReady();
        when(peers.measurement(43L)).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            throw new PricingError(503, "measurement unavailable");
        });
        assertThrows(PricingError.class, () -> pricing.settle(43L, driver));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM pricing_bill", Integer.class));
    }

    @Test
    void expiredQuoteCannotBeClaimedButValidExistingOrderCanSettle() {
        var quote = orderReady();
        db.update("UPDATE pricing_quote SET expires_at=0 WHERE id=?", quote.id());
        assertEquals(409, assertThrows(PricingError.class, () -> pricing.usableQuote(quote.id())).status);
        assertEquals(409, assertThrows(PricingError.class, () -> pricing.claim(quote.id(), 43L)).status);
        assertEquals(2000L, pricing.settle(43L, driver).amountFen());
    }

    @Test
    void driverAndPassengerCannotAccessAnotherPersonsBill() {
        orderReady();
        assertEquals(403,
            assertThrows(PricingError.class, () -> pricing.settle(43L, new Peers.Identity(20L, "DRIVER"))).status);
        pricing.settle(43L, driver);
        assertEquals(403, assertThrows(PricingError.class,
            () -> pricing.visibleBill(43L, new Peers.Identity(32L, "PASSENGER"))).status);
    }

    @Test
    void closingRequiresNoActivityAndSuccessfulUpstreamCheck() {
        var close = new City("XIAN", "西安", false);
        for (Peers.Occupancy occupied : new Peers.Occupancy[] {new Peers.Occupancy(1L, 0L, 0L),
            new Peers.Occupancy(0L, 1L, 0L), new Peers.Occupancy(0L, 0L, 1L)}) {
            when(peers.occupancy("XIAN")).thenReturn(occupied);
            assertEquals(409, assertThrows(PricingError.class, () -> pricing.updateCity(close)).status);
            assertEquals("ENABLED", pricing.cities(false, 0, 2, "code").get(0).status());
        }
        when(peers.occupancy("XIAN")).thenThrow(new PricingError(503, "timeout"));
        assertEquals(503, assertThrows(PricingError.class, () -> pricing.updateCity(close)).status);
        assertEquals("ENABLED", pricing.cities(false, 0, 2, "code").get(0).status());
    }

    @Test
    void occupancyCheckReleasesTransactionAndRejectsNewWorkBeforeRouteLookup() {
        var quote = orderReady();
        var bound = pricing.quote(2L, new QuoteInput("XIAN", "STANDARD", "route-1"));
        pricing.claim(bound.id(), 44L);
        pricing.release(bound.id(), 44L, false);
        var stop = new City("XIAN", "西安", false);
        when(peers.occupancy("XIAN")).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            var city = pricing.cities(true, 0, 2, "code").get(0);
            assertEquals("CHECKING", city.status());
            assertFalse(city.enabled());
            assertTrue(pricing.cities(false, 0, 2, "code").isEmpty());
            assertEquals(409, assertThrows(PricingError.class, () -> pricing.usableQuote(quote.id())).status);
            assertEquals(409, assertThrows(PricingError.class, () -> pricing.claim(quote.id(), 43L)).status);
            assertEquals(bound, pricing.claim(bound.id(), 44L));
            assertEquals(409, assertThrows(PricingError.class,
                () -> pricing.quote(2L, new QuoteInput("XIAN", "STANDARD", "new-route"))).status);
            return new Peers.Occupancy(0L, 0L, 0L);
        });
        pricing.updateCity(stop);
        verify(peers, never()).route("new-route");
        assertEquals("DISABLED", pricing.cities(true, 0, 2, "code").get(0).status());
    }

    @Test
    void routeResponseCannotCreateAQuoteIfCityClosedDuringLookup() {
        when(peers.occupancy("XIAN")).thenReturn(new Peers.Occupancy(0L, 0L, 0L));
        when(peers.route("in-flight")).thenAnswer(invocation -> {
            pricing.updateCity(new City("XIAN", "西安", false));
            return new Peers.Route("in-flight", "XIAN", 5000L, 600L, null);
        });
        assertEquals(409, assertThrows(PricingError.class,
            () -> pricing.quote(2L, new QuoteInput("XIAN", "STANDARD", "in-flight"))).status);
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM pricing_quote", Integer.class));
    }

    @Test
    void lateSuccessCannotCloseCityOrClearReplacementLease() {
        when(peers.occupancy("XIAN")).thenAnswer(invocation -> {
            // Simulate another instance taking ownership before the original response arrives.
            assertEquals(1, db.update("UPDATE pricing_city_stop_check SET token=? WHERE city_code=?",
                java.util.UUID.randomUUID().toString(), "XIAN"));
            return new Peers.Occupancy(0L, 0L, 0L);
        });
        var stop = new City("XIAN", "西安", false);
        assertEquals(409, assertThrows(PricingError.class, () -> pricing.updateCity(stop)).status);
        assertEquals("CHECKING", pricing.cities(true, 0, 2, "code").get(0).status());
        db.update("UPDATE pricing_city_stop_check SET expires_at='2000-01-01 00:00:00' WHERE city_code='XIAN'");
        assertEquals("ENABLED", pricing.cities(false, 0, 2, "code").get(0).status());
    }

    @Test
    void aBookingGuardPreventsClosingWhileOrderCreationIsInFlight() {
        var quote = orderReady();
        when(peers.occupancy("XIAN")).thenReturn(new Peers.Occupancy(0L, 0L, 0L));
        pricing.claim(quote.id(), 43L);
        assertEquals(quote, pricing.claim(quote.id(), 43L));
        assertThrows(PricingError.class, () -> pricing.claim(quote.id(), 54L));
        assertThrows(PricingError.class, () -> pricing.updateCity(new City("XIAN", "西安", false)));
        pricing.release(quote.id(), 43L, false);
        assertThrows(PricingError.class, () -> pricing.claim(quote.id(), 44L));
        pricing.updateCity(new City("XIAN", "西安", false));
        assertThrows(PricingError.class, () -> pricing.claim(quote.id(), 43L));
    }

    @Test
    void concurrentSettlementWritesOnlyOneBill() throws Exception {
        orderReady();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        Callable<Document> settle = () -> {
            start.await();
            return pricing.settle(43L, driver);
        };
        try {
            Future<Document> a = pool.submit(settle), b = pool.submit(settle);
            start.countDown();
            assertEquals(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM pricing_bill", Integer.class));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void cityScopeAndOrderStateMustMatch() {
        Document quote = orderReady();
        when(peers.order(43L)).thenReturn(new Peers.Order(43L, 2L, 10L, "IN_PROGRESS", quote.id(), "XIAN"));
        assertThrows(PricingError.class, () -> pricing.settle(43L, driver));
        when(peers.order(43L)).thenReturn(new Peers.Order(43L, 2L, 10L, "FINISHED", quote.id(), "XIAN"));
        when(peers.measurement(43L)).thenReturn(new Peers.Route("route-1", "OTHER", 5000L, 500L, "v1"));
        assertThrows(PricingError.class, () -> pricing.settle(43L, driver));
    }
}
