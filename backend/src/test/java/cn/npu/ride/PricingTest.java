package cn.npu.ride;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
    properties = {"spring.datasource.url=jdbc:h2:mem:pricing_test;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"})
class PricingTest extends CachedRouteFixture {
    @Autowired
    DriverEligibilityService eligibility;
    @Autowired
    PricingService fares;
    @Autowired
    AuthService auth;
    @Autowired
    OrderService orders;
    @Autowired
    JdbcTemplate db;
    AuthService.User passenger, driver;

    BigDecimal n(String v) {
        return new BigDecimal(v);
    }

    @BeforeEach
    void setup() {
        for (String t : new String[] {"ride_refund_receipt", "ride_cancellation", "ride_booking", "fare_bills",
            "fare_order_quotes", "fare_quotes", "fare_rules", "fare_cities", "ride_events", "ride_orders",
            "ride_users"}) {
            db.update("DELETE FROM " + t);
        }
        passenger = auth.register("pricing_passenger", "test-password", "PASSENGER");
        driver = auth.register("pricing_driver", "test-password", "DRIVER");
        fares.city("XIAN", "西安", true);
        fares.rule("XIAN", "STANDARD", n("10"), n("3"), n("2"), n("0.1"));
        IdentityFixture.submit(db, driver.id(), "陕A10206", "STANDARD");
        eligibility.approveAndBind(driver.id(), "陕A10206", "STANDARD");
        driver = auth.find(driver.id());
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> quote() {
        return (Map<String, Object>)fares.quote(passenger.id(), "XIAN", "STANDARD", cacheRoute(5000, 600), n("5"),
            n("10"));
    }

    @Test
    void quoteAndVersionArePersistent() {
        var q = quote();
        assertEquals(n("15.00"), q.get("amount"));
        fares.rule("XIAN", "STANDARD", n("20"), n("3"), n("2"), n("0"));
        assertEquals(n("24.00"), quote().get("amount"));
        assertEquals(n("15.00"),
            db.queryForObject("SELECT amount FROM fare_quotes WHERE id=?", BigDecimal.class, q.get("id")));
        assertEquals(2, fares.rules("XIAN").size());
    }

    @Test
    void closedCityAndUnknownVehicleRejected() {
        fares.city("XIAN", "西安", false);
        assertThrows(ApiError.Failure.class, this::quote);
        assertTrue(fares.cities(false).isEmpty());
    }

    @Test
    void quotedOrderBindsOnceAndCityCannotClose() {
        var q = quote();
        String id = q.get("id").toString();
        var first = orders.createQuoted(passenger, id, "学校", "车站", id);
        assertEquals(n("15.00"), first.get("amount"));
        assertEquals(first.get("id"), orders.createQuoted(passenger, id, "学校", "车站", id).get("id"));
        assertThrows(ApiError.Failure.class, () -> orders.createQuoted(passenger, id, "其他地点", "车站", id));
        assertThrows(ApiError.Failure.class, () -> fares.city("XIAN", "西安", false));
    }

    @Test
    void finalBillUsesOriginalRuleAndProtectsAccessAndRetry() {
        var q = quote();
        long id = legacyOrder(passenger, "STANDARD", 5);
        db.update("UPDATE ride_orders SET driver_id=?,status='FINISHED' WHERE id=?", driver.id(), id);
        fares.rule("XIAN", "STANDARD", n("100"), n("0"), n("10"), n("0"));
        String quote = q.get("id").toString();
        assertThrows(ApiError.Failure.class, () -> fares.settle(passenger, id, quote, n("7"), n("20")));
        @SuppressWarnings("unchecked")
        var bill = (Map<String, Object>)fares.settle(driver, id, quote, n("7"), n("20"));
        assertEquals(n("20.00"), bill.get("amount"));
        assertEquals(bill, fares.settle(driver, id, quote, n("7"), n("20")));
        assertThrows(ApiError.Failure.class, () -> fares.settle(driver, id, quote, n("8"), n("20")));
        assertEquals(n("20.00"), orders.detail(passenger, id).get("amount"));
        assertThrows(ApiError.Failure.class, () -> fares.city("XIAN", "西安", false));
        assertNotNull(fares.bill(passenger, id));
    }

    @Test
    void expiredQuoteCannotSettle() {
        var q = quote();
        db.update("UPDATE fare_quotes SET expires_at=DATEADD('MINUTE',-1,CURRENT_TIMESTAMP) WHERE id=?", q.get("id"));
        long id = legacyOrder(passenger, "STANDARD", 5);
        db.update("UPDATE ride_orders SET driver_id=?,status='FINISHED' WHERE id=?", driver.id(), id);
        assertThrows(ApiError.Failure.class, () -> fares.settle(driver, id, q.get("id").toString(), n("5"), n("10")));
    }
}
