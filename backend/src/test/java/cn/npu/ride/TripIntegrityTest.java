package cn.npu.ride;

import cn.npu.ride.integration.BookingService;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.time.Times;
import com.rh.dispatch.domain.model.WorkStatus;
import com.rh.dispatch.domain.service.CitySettingService;
import com.rh.dispatch.domain.service.LocationService;
import com.rh.dispatch.domain.service.WorkStatusService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** T02、T03、T06、T07。各用例独立用户与城市，接单和取消由两个独立事务提交。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:trip_integrity;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.data.redis.port=1", "rh.dispatch.timeout-scan-interval-ms=3600000"
})
class TripIntegrityTest extends CachedRouteFixture {
    @Autowired LocationService locations;
    @Autowired BookingService booking;
    @Autowired DriverEligibilityService eligibility;
    private static final String PASSWORD = "Trip-check-741!";
    private static final TripRoute ROUTE = new TripRoute("校园南门", "火车站",
            n("108.940174"), n("34.341568"), n("108.948874"), n("34.351068"));
    @Autowired AuthService auth;
    @Autowired OrderService orders;
    @Autowired PricingService pricing;
    @Autowired CitySettingService settings;
    @Autowired WorkStatusService work;
    @Autowired JdbcTemplate db;
    private AuthService.User passenger, driver;
    private String driverId, city, cityName;

    @BeforeEach
    void prepare() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        passenger = auth.register("pax_" + suffix, PASSWORD, "PASSENGER");
        long id = auth.register("drv_" + suffix, PASSWORD, "DRIVER").id();
        eligibility.approveAndBind(id, "陕C" + String.format("%05d", id), "ECONOMY");
        driver = auth.find(id);
        driverId = Long.toString(id);
        city = "LAB" + driverId;
        cityName = "西安测试城" + driverId;
        pricing.city(city, cityName, true);
        pricing.rule(city, "ECONOMY", n("10"), n("3"), n("2"), n("0.5"));
    }

    private static BigDecimal n(String value) { return new BigDecimal(value); }

    private static void rejected(int status, Executable operation) {
        assertEquals(status, assertThrows(ApiError.Failure.class, operation).status());
    }

    private void online() {
        settings.setOperatingCities(driverId, List.of(city), null);
        assertTrue(locations.upload(driverId, new LocationService.UploadCommand(null,
                ROUTE.originLng().doubleValue(), ROUTE.originLat().doubleValue(), 15, null, 1)).accepted());
        orders.online(driver, true);
        driver = auth.find(driver.id());
        assertTrue(driver.online());
        assertEquals(WorkStatus.ONLINE, work.get(driverId).workStatus());
    }

    private String quote(TripRoute route) {
        return pricing.quote(passenger.id(), city, "ECONOMY", cacheRoute(5000, 600),
                n("5"), n("10"), route).get("id").toString();
    }

    private long create(String quote) {
        var order = orders.createQuoted(passenger, quote, ROUTE.origin(), ROUTE.destination(), quote);
        long id = ((Number) order.get("id")).longValue();
        if (driver.online() && order.get("status").equals("WAITING")) booking.dispatch(passenger, id);
        return id;
    }

    @Test
    void cityRequiredForBothOnlineEntrypointsAndCannotCloseUntilDriverLeaves() {
        rejected(409, () -> orders.online(driver, true));
        assertEquals(ErrorCode.CITY_NOT_SET,
                assertThrows(BizException.class, () -> work.goOnline(driverId, null)).errorCode());
        assertFalse(auth.find(driver.id()).online());
        assertEquals(WorkStatus.OFFLINE, work.get(driverId).workStatus());

        online();
        // 没有活动订单，只有司机在线也应阻止停用。
        rejected(409, () -> pricing.city(city, cityName, false));
        assertTrue(pricing.cities(false).stream().anyMatch(row -> city.equals(row.get("code"))));
        orders.online(driver, false);
        pricing.city(city, cityName, false);
        assertFalse(pricing.cities(false).stream().anyMatch(row -> city.equals(row.get("code"))));
        assertEquals(ErrorCode.CITY_NOT_OPEN,
                assertThrows(BizException.class, () -> orders.online(driver, true)).errorCode());
        assertFalse(auth.find(driver.id()).online());
        assertEquals(WorkStatus.OFFLINE, work.get(driverId).workStatus());
    }

    @Test
    void routeCannotChangeEvenBeforeFirstOrderAndCoordinatesSurviveRetry() {
        var route = new TripRoute(ROUTE.origin(), ROUTE.destination(),
                n("108.940174"), n("34.341568"), n("108.948874"), n("34.351068"));
        String quote = quote(route);
        rejected(409, () -> orders.createQuoted(passenger, quote, "北门", route.destination(), quote));
        rejected(409, () -> orders.createQuoted(passenger, quote, route.origin(), "机场", quote));
        assertTrue(orders.list(passenger).isEmpty());
        long id = create(quote);
        assertEquals(id, create(quote));
        var order = orders.detail(passenger, id);
        assertEquals(route.originLng(), order.get("origin_lng"));
        assertEquals(route.originLat(), order.get("origin_lat"));
        assertEquals(route.destLng(), order.get("dest_lng"));
        assertEquals(route.destLat(), order.get("dest_lat"));
        assertEquals(1, orders.events(passenger, id).size());
        orders.action(passenger, id, "cancel");
        assertEquals(id, create(quote));
        assertEquals("CANCELLED", orders.detail(passenger, id).get("status"));
        assertEquals(1, orders.list(passenger).size());
    }

    @Test
    void directOrderServiceAlsoRequiresCurrentProviderAndMatchingDistance() {
        String wrongDistance = pricing.quote(passenger.id(), city, "ECONOMY", cacheRoute(5100, 600),
                n("5"), n("10"), ROUTE).get("id").toString();
        rejected(409, () -> create(wrongDistance));
        String untrusted = quote(ROUTE);
        db.update("UPDATE t_route_cache SET provider='TEST' WHERE route_id=(SELECT route_id FROM fare_quotes WHERE id=?)", untrusted);
        rejected(409, () -> create(untrusted));
        String expired = quote(ROUTE);
        // 路线缓存以 UTC DATETIME 写入，不能把数据库本地时钟直接当作 UTC。
        assertEquals(1, db.update("UPDATE t_route_cache SET expires_at=? WHERE route_id=(SELECT route_id FROM fare_quotes WHERE id=?)",
                Times.toDb(Instant.now().minusSeconds(60)), expired));
        assertEquals(ErrorCode.ROUTE_NOT_FOUND, assertThrows(BizException.class, () -> create(expired)).errorCode());
        assertTrue(orders.list(passenger).isEmpty());
    }

    @Test
    void expiredQuoteAndCityClosedAfterQuotingCannotCreateOrders() {
        String expired = quote(ROUTE);
        db.update("UPDATE fare_quotes SET expires_at=DATEADD('MINUTE',-1,CURRENT_TIMESTAMP) WHERE id=?", expired);
        rejected(409, () -> create(expired));
        String closed = quote(ROUTE);
        pricing.city(city, cityName, false);
        rejected(409, () -> create(closed));
        assertTrue(orders.list(passenger).isEmpty());
    }

    @Test
    void cancellationAndAcceptanceCommitExactlyOneOutcome() throws Exception {
        online();
        String quote = quote(ROUTE);
        long id = create(quote);
        var start = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        boolean accepted;
        try {
            var accept = pool.submit(() -> race(start, driver, id, "accept"));
            var cancel = pool.submit(() -> race(start, passenger, id, "cancel"));
            accepted = accept.get(15, TimeUnit.SECONDS);
            assertNotEquals(accepted, cancel.get(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        var order = orders.detail(passenger, id);
        assertEquals(accepted ? "ACCEPTED" : "CANCELLED", order.get("status"));
        assertEquals(accepted ? Long.valueOf(driver.id()) : null, order.get("driver_id"));
        assertEquals(2, ((Number) order.get("version")).intValue());
        var availability = work.get(driverId);
        assertEquals(accepted ? WorkStatus.BUSY : WorkStatus.ONLINE, availability.workStatus());
        assertEquals(accepted ? Long.toString(id) : null, availability.currentOrderId());
        // 重放获胜动作不会多记一条事件，失败一方也不能改变已提交的结果。
        if (accepted) {
            orders.action(driver, id, "accept");
            rejected(409, () -> orders.action(passenger, id, "cancel"));
        } else {
            orders.action(passenger, id, "cancel");
            rejected(409, () -> orders.action(driver, id, "accept"));
        }
        assertEquals(List.of("CREATE", accepted ? "accept" : "cancel"),
                orders.events(passenger, id).stream().map(row -> row.get("action")).toList());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM fare_bills WHERE order_id=?", Integer.class, id));
    }

    private boolean race(CyclicBarrier start, AuthService.User user, long id, String action) throws Exception {
        start.await(10, TimeUnit.SECONDS);
        try {
            orders.action(user, id, action);
            return true;
        } catch (ApiError.Failure conflict) {
            assertEquals(409, conflict.status());
            return false;
        }
    }

    @Test
    void boundTripUsesOriginalQuoteAndOnlyAssignedDriverCanRequestExactSettlement() {
        online();
        var other = auth.register("other_" + driverId, PASSWORD, "DRIVER");
        String quote = quote(ROUTE);
        pricing.rule(city, "ECONOMY", n("100"), n("0"), n("10"), n("0"));
        String replacement = quote(ROUTE);
        long id = create(quote);
        orders.action(driver, id, "accept");
        rejected(409, () -> orders.action(driver, id, "arrive"));
        rejected(409, () -> pricing.settleAndRequest(driver, id, n("8"), n("20")));
        for (String step : List.of("depart", "arrive", "start")) orders.action(driver, id, step);
        assertTrue(locations.upload(driverId, new LocationService.UploadCommand(Long.toString(id),
                ROUTE.destLng().doubleValue(), ROUTE.destLat().doubleValue(), 15, null, 2)).accepted());
        orders.action(driver, id, "finish");

        rejected(409, () -> orders.action(driver, id, "request-payment"));
        rejected(403, () -> pricing.settleAndRequest(passenger, id, n("8"), n("20")));
        rejected(403, () -> pricing.settleAndRequest(other, id, n("8"), n("20")));
        rejected(409, () -> pricing.settle(driver, id, replacement, n("8"), n("20")));
        rejected(404, () -> pricing.bill(passenger, id));
        var before = orders.detail(passenger, id);
        assertEquals("FINISHED", before.get("status"));
        assertEquals(n("19.00"), before.get("amount"));

        var bill = pricing.settleAndRequest(driver, id, n("8"), n("20"));
        assertEquals(bill, pricing.settleAndRequest(driver, id, n("8.00"), n("20.0")));
        rejected(409, () -> pricing.settleAndRequest(driver, id, n("8"), n("21")));
        rejected(409, () -> pricing.settleAndRequest(driver, id, n("9"), n("20")));
        rejected(403, () -> pricing.settleAndRequest(other, id, n("8"), n("20")));
        rejected(403, () -> pricing.bill(other, id));
        assertEquals(bill, pricing.bill(passenger, id));
        var after = orders.detail(passenger, id);
        assertEquals("PAYMENT_REQUESTED", after.get("status"));
        assertEquals(quote, after.get("quote_id"));
        assertEquals(n("19.00"), after.get("quoted_amount"));
        assertEquals(n("30.00"), after.get("amount"));
        assertEquals(n("8.00"), after.get("actual_km"));
        assertEquals(n("20.00"), after.get("actual_minutes"));
        assertEquals(1L, orders.events(passenger, id).stream()
                .filter(row -> "request-payment".equals(row.get("action"))).count());
        rejected(409, () -> orders.action(passenger, id, "pay"));
        rejected(403, () -> orders.action(other, id, "remind-payment"));
        rejected(403, () -> orders.action(passenger, id, "remind-payment"));
        orders.action(driver, id, "remind-payment");
        rejected(429, () -> orders.action(driver, id, "remind-payment"));
        assertEquals(2, db.queryForObject("""
                SELECT COUNT(*) FROM t_event_outbox WHERE aggregate_id=?
                    AND event_type IN ('PAY_REQUEST','PAY_REMINDER')
                """, Integer.class, "order:" + id));
        assertEquals("PAYMENT_REQUESTED", orders.detail(passenger,id).get("status"));
    }
}
