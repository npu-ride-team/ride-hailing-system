package cn.npu.ride;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.time.Times;
import com.rh.dispatch.domain.model.LocationFix;
import com.rh.dispatch.domain.model.WorkStatus;
import com.rh.dispatch.domain.service.CitySettingService;
import com.rh.dispatch.domain.service.LocationService;
import com.rh.dispatch.domain.service.WorkStatusService;
import com.rh.dispatch.infra.persistence.LocationRepository;

import cn.npu.ride.integration.BookingService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** T02、T03、T06、T07。各用例独立用户与城市，接单和取消由两个独立事务提交。 */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:trip_integrity;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.data.redis.port=1", "rh.dispatch.timeout-scan-interval-ms=3600000"})
@AutoConfigureMockMvc
class TripIntegrityTest extends CachedRouteFixture {
    @Autowired
    MockMvc mvc;
    @Autowired
    LocationService locations;
    @Autowired
    TripMeter meter;
    @Autowired
    com.rh.map.infra.persistence.RouteCacheRepository routes;
    @Autowired
    BookingService booking;
    @Autowired
    DriverEligibilityService eligibility;
    private static final String PASSWORD = "Trip-check-741!";
    private static final TripRoute ROUTE =
        new TripRoute("校园南门", "火车站", n("108.940174"), n("34.341568"), n("108.948874"), n("34.351068"));
    @Autowired
    AuthService auth;
    @Autowired
    OrderService orders;
    @Autowired
    PricingService pricing;
    @Autowired
    CityServiceCatalog catalog;
    @Autowired
    CitySettingService settings;
    @Autowired
    WorkStatusService work;
    @Autowired
    JdbcTemplate db;
    private AuthService.User passenger, driver;
    private String driverId, city, cityName;

    @BeforeEach
    void prepare() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        passenger = auth.register("pax_" + suffix, PASSWORD, "PASSENGER");
        long id = auth.register("drv_" + suffix, PASSWORD, "DRIVER").id();

        driverId = Long.toString(id);
        city = "LAB" + driverId;
        cityName = "西安测试城" + driverId;
        pricing.city(city, cityName, true);
        pricing.rule(city, "ECONOMY", n("10"), n("3"), n("2"), n("0.5"));
        String plate = "陕C" + String.format("%05d", id);
        IdentityFixture.submit(db, id, plate, "ECONOMY", city);
        eligibility.approveAndBind(id, plate, "ECONOMY");
        driver = auth.find(id);
    }

    private static BigDecimal n(String value) {
        return new BigDecimal(value);
    }

    @Test
    void refreshingExpiredProviderRouteReplacesIdAndSnapshotTogether() {
        var old = cacheRoute(5000, 600);
        db.update("UPDATE t_route_cache SET expires_at=? WHERE route_id=?", Times.toDb(Instant.now().minusSeconds(2)),
            old);
        assertTrue(routes.findById(old).isEmpty());
        var next = UUID.randomUUID().toString();
        var row = new com.rh.map.domain.model.RouteRecord(next, old, 108.940174, 34.341568, 108.948874, 34.351068,
            "DEFAULT", 6200, 720, "[]", "AMAP", Instant.now().plusSeconds(900));
        assertEquals(next, routes.upsertAndGetId(row));
        assertTrue(routes.findById(old).isEmpty());
        assertEquals(6200, routes.findByKey(old).orElseThrow().distanceMeters());
        assertEquals(next, routes.findByKey(old).orElseThrow().routeId());
        var fare = pricing.quote(passenger.id(), city, "ECONOMY", next, n("6.20"), n("12"), ROUTE);
        long id = create(fare.get("id").toString());
        assertEquals(n("6.20"), orders.detail(passenger, id).get("distance_km"));
    }

    private static void rejected(int status, Executable operation) {
        assertEquals(status, assertThrows(ApiError.Failure.class, operation).status());
    }

    private void online() {
        settings.setOperatingCities(driverId, List.of(city), null);
        assertTrue(locations.upload(driverId, new LocationService.UploadCommand(null, ROUTE.originLng().doubleValue(),
            ROUTE.originLat().doubleValue(), 15, null, 1)).accepted());
        orders.online(driver, true);
        driver = auth.find(driver.id());
        assertTrue(driver.online());
        assertEquals(WorkStatus.ONLINE, work.get(driverId).workStatus());
    }

    @Test
    void disabledServiceRejectsNewQuotesAndUnusedQuotesButPreservesOrders() {
        var off = new CityServiceCatalog.Switch(city, "ECONOMY", false);
        rejected(409, () -> catalog.change(off));
        rejected(409, () -> catalog.change(new CityServiceCatalog.Switch(city, "PREMIUM", true)));
        pricing.rule(city, "STANDARD", n("15"), n("2"), n("3"), n("1"));
        String first = quote(ROUTE);
        catalog.change(off);
        rejected(409, () -> quote(ROUTE));
        rejected(409, () -> create(first));
        assertEquals(List.of("STANDARD"), catalog.change(off).carTypes());
        catalog.change(new CityServiceCatalog.Switch(city, "ECONOMY", true));
        assertEquals(2, pricing.rules(city).size());
        online();
        rejected(409, () -> catalog.change(off));
        orders.online(driver, false);
        driver = auth.find(driver.id());
        String second = quote(ROUTE);
        long id = create(second);
        rejected(409, () -> catalog.change(off));
        orders.action(passenger, id, "cancel");
        catalog.change(off);
        assertEquals(id, create(second));
        assertEquals("CANCELLED", orders.detail(passenger, id).get("status"));
    }

    @Test
    void sameRouteHasIndependentPricesAndCannotBeBookedAsAnotherType() {
        pricing.rule(city, "STANDARD", n("15"), n("2"), n("3"), n("1"));
        String route = cacheRoute(5000, 600);
        var economy = booking.quote(passenger, route, city, "ECONOMY");
        var standard = booking.quote(passenger, route, city, "STANDARD");
        assertNotEquals(economy.get("quoteId"), standard.get("quoteId"));
        assertEquals(1900L, economy.get("amountFen"));
        assertEquals(3400L, standard.get("amountFen"));
        var wrong = new BookingService.Booking((String)economy.get("quoteId"), route, "STANDARD", ROUTE.origin(),
            ROUTE.destination());
        rejected(409, () -> booking.create(passenger, "cross-type", wrong));
        assertTrue(orders.list(passenger).isEmpty());
    }

    private String quote(TripRoute route) {
        return pricing.quote(passenger.id(), city, "ECONOMY", cacheRoute(5000, 600), n("5"), n("10"), route).get("id")
            .toString();
    }

    private long create(String quote) {
        var order = orders.createQuoted(passenger, quote, ROUTE.origin(), ROUTE.destination(), quote);
        long id = ((Number)order.get("id")).longValue();
        if (driver.online() && order.get("status").equals("WAITING")) {
            booking.dispatch(passenger, id);
        }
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
        assertTrue(pricing.cities(false).stream().anyMatch(row -> city.equals(row.code())));
        orders.online(driver, false);
        pricing.city(city, cityName, false);
        assertFalse(pricing.cities(false).stream().anyMatch(row -> city.equals(row.code())));
        assertEquals(ErrorCode.CITY_NOT_OPEN,
            assertThrows(BizException.class, () -> orders.online(driver, true)).errorCode());
        assertFalse(auth.find(driver.id()).online());
        assertEquals(WorkStatus.OFFLINE, work.get(driverId).workStatus());
    }

    @Test
    void routeCannotChangeEvenBeforeFirstOrderAndCoordinatesSurviveRetry() {
        var route = new TripRoute(ROUTE.origin(), ROUTE.destination(), n("108.940174"), n("34.341568"), n("108.948874"),
            n("34.351068"));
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
        String wrongDistance = pricing
            .quote(passenger.id(), city, "ECONOMY", cacheRoute(5100, 600), n("5"), n("10"), ROUTE).get("id").toString();
        rejected(409, () -> create(wrongDistance));
        String untrusted = quote(ROUTE);
        db.update(
            "UPDATE t_route_cache SET provider='TEST' WHERE route_id=(SELECT route_id FROM fare_quotes WHERE id=?)",
            untrusted);
        rejected(409, () -> create(untrusted));
        String expired = quote(ROUTE);
        // 路线缓存以 UTC DATETIME 写入，不能把数据库本地时钟直接当作 UTC。
        assertEquals(1,
            db.update(
                "UPDATE t_route_cache SET expires_at=? WHERE route_id=(SELECT route_id FROM fare_quotes WHERE id=?)",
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
    void cancelledOrderDoesNotReportACompetingDriver() {
        online();
        long id = create(quote(ROUTE));
        orders.action(passenger, id, "cancel");
        var rejected = assertThrows(ApiError.Failure.class, () -> orders.action(driver, id, "accept"));
        assertEquals(409, rejected.status());
        assertTrue(rejected.getMessage().contains("已取消"));
    }

    @Test
    void staleDriverCommandCannotBecomeValidAfterAnotherRequestAdvancesTheTrip() {
        online();
        long id = create(quote(ROUTE));
        orders.action(driver, id, "accept", 1L);
        orders.action(driver, id, "depart", 2L);
        // 司机在版本 2 时提交的“到达”在版本 3 才进入事务，此时状态合法，但版本已旧。
        rejected(409, () -> orders.action(driver, id, "arrive", 2L));
        var current = orders.detail(driver, id);
        assertEquals("PICKING_UP", current.get("status"));
        assertEquals(3, ((Number)current.get("version")).longValue());
        assertEquals(List.of("CREATE", "accept", "depart"),
            orders.events(driver, id).stream().map(event -> event.get("action")).toList());
        assertEquals("ARRIVED", orders.action(driver, id, "arrive", 3L).get("status"));
    }

    @Test
    void legacyCancelRecordsExactlyOneSnapshotAndCannotCancelAfterAcceptance() {
        long first = create(quote(ROUTE));
        orders.action(passenger, first, "cancel");
        orders.action(passenger, first, "cancel");
        assertEquals(List.of("PASSENGER:WAITING"), db.queryForList("""
            SELECT CONCAT(actor_role, ':', prior_status) FROM ride_cancellation WHERE order_id=?
            """, String.class, first));
        online();
        long second = create(quote(ROUTE));
        orders.action(driver, second, "accept");
        rejected(409, () -> orders.action(passenger, second, "cancel"));
        assertEquals("ACCEPTED", orders.detail(passenger, second).get("status"));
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
        assertEquals(2, ((Number)order.get("version")).intValue());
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

    private long deliveredWithoutMeter() {
        long id = startRide();
        var start = Instant.now().minusSeconds(1800).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var end = start.plusSeconds(120);
        // 在隔离库还原旧版已送达、尚未手工结算的订单。首尾以外的坐标不能计入。
        point(id, 2, false, start.minusSeconds(5));
        point(id, 3, true, start.plusSeconds(1));
        point(id, 4, false, end.minusSeconds(1));
        point(id, 5, true, end.plusSeconds(5));
        db.update("DELETE FROM ride_trip_meter WHERE order_id=?", id);
        db.update("UPDATE ride_events SET created_at=? WHERE order_id=? AND action='start'",
            java.sql.Timestamp.from(start), id);
        db.update("UPDATE ride_orders SET status='FINISHED' WHERE id=?", id);
        db.update("INSERT INTO ride_events(order_id,actor_id,action,created_at) VALUES(?,?,'finish',?)", id,
            driver.id(), java.sql.Timestamp.from(end));
        return id;
    }

    @Test
    void recoveryUsesOnlyOriginalEventsAndServerPointsAndDoesNotRebill() throws Exception {
        long id = deliveredWithoutMeter();
        rejected(403, () -> meter.recoverFinished(id, passenger));
        var other = auth.register("unknown_" + driverId, PASSWORD, "DRIVER");
        rejected(403, () -> meter.recoverFinished(id, other));
        db.update("UPDATE t_driver_location SET accuracy_m=500 WHERE driver_id=? AND seq=4", driverId);
        rejected(409, () -> meter.recoverFinished(id, driver));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM ride_trip_meter WHERE order_id=?", Integer.class, id));
        db.update("UPDATE t_driver_location SET accuracy_m=15 WHERE driver_id=? AND seq=4", driverId);
        var admin = admin();
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return meter.recoverFinished(id, driver);
            });
            var second = pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return meter.recoverFinished(id, admin);
            });
            assertEquals(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        }
        var recovered = meter.read(id);
        assertEquals(3L, recovered.firstSeq());
        assertEquals(4L, recovered.lastSeq());
        assertEquals(2, recovered.samples());
        assertEquals(120L, recovered.durationSeconds());
        assertEquals(n("11.00"), recovered.amount());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM fare_bills WHERE order_id=?", Integer.class, id));
        assertEquals(1L,
            orders.events(driver, id).stream().filter(e -> "meter-recovered".equals(e.get("action"))).count());
        assertEquals("PAYMENT_REQUESTED", orders.action(driver, id, "request-payment").get("status"));
    }

    private String token(AuthService.User user) {
        return "Bearer " + auth.login(user.username(), PASSWORD).get("token");
    }

    @Test
    void recoveryHonorsTheSameHistoryWindowAsMeterReadsAndKeepsOneBill() throws Exception {
        long id = deliveredWithoutMeter();
        String path = "/api/orders/" + id + "/meter";
        String recover = path + "/recover";
        String driverToken = token(driver), adminToken = token(admin());
        var other = auth.register("other_drv_" + driverId, PASSWORD, "DRIVER");
        String ledger = "SELECT COUNT(*) FROM money_ledger WHERE owner_id IN (?,?)";
        int entries = db.queryForObject(ledger, Integer.class, passenger.id(), driver.id());
        mvc.perform(post(recover)).andExpect(status().isUnauthorized());
        for (var user : List.of(passenger, other)) {
            mvc.perform(post(recover).header("Authorization", token(user))).andExpect(status().isForbidden());
        }
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM fare_bills WHERE order_id=?", Integer.class, id));
        mvc.perform(post(recover).header("Authorization", driverToken)).andExpect(status().isOk())
            .andExpect(jsonPath("$.durationSeconds").value(120));
        String billQuery = "SELECT * FROM fare_bills WHERE order_id=?";
        var bill = db.queryForMap(billQuery, id);
        assertEquals(n("11.00"), bill.get("amount"));
        assertEquals("FINISHED", orders.detail(driver, id).get("status"));

        db.update("UPDATE ride_orders SET created_at=DATEADD('MONTH',-13,CURRENT_TIMESTAMP) WHERE id=?", id);
        mvc.perform(post(recover).header("Authorization", driverToken)).andExpect(status().isOk());
        db.update("UPDATE ride_orders SET status='PAID',created_at=DATEADD('MONTH',-11,CURRENT_TIMESTAMP) WHERE id=?",
            id);
        mvc.perform(post(recover).header("Authorization", driverToken)).andExpect(status().isOk());
        db.update("UPDATE ride_orders SET created_at=DATEADD('MONTH',-13,CURRENT_TIMESTAMP) WHERE id=?", id);
        mvc.perform(get(path).header("Authorization", driverToken)).andExpect(status().isNotFound());
        mvc.perform(post(recover).header("Authorization", driverToken)).andExpect(status().isNotFound());
        mvc.perform(post(recover).header("Authorization", adminToken)).andExpect(status().isOk())
            .andExpect(jsonPath("$.durationSeconds").value(120));
        assertEquals(bill, db.queryForMap(billQuery, id));
        assertEquals(1, db.queryForObject(
            "SELECT COUNT(*) FROM ride_events WHERE order_id=? AND action='meter-recovered'", Integer.class, id));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM money_payments WHERE order_id=?", Integer.class, id));
        assertEquals(entries, db.queryForObject(ledger, Integer.class, passenger.id(), driver.id()));
    }

    @Test
    void meterFiltersRapidRoundTripButPreservesFastProgress() {
        long id = startRide();
        var start = backdate(id);
        point(id, 2, false, start.plusSeconds(1));
        point(id, 3, true, start.plusSeconds(2));
        assertEquals(0, meter.read(id).distanceMeters());
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM t_driver_location WHERE order_id=?", Integer.class,
            Long.toString(id)));
        // 跳出再折返后的连续前进仍计入。原始轨迹全部保留，只有孤立的折返点不计费。
        point(id, 4, false, start.plusSeconds(3));
        point(id, 5, false, start.plusSeconds(4));
        long direct = com.rh.common.geo.GeoMath.distanceMetersRounded(ROUTE.originLng().doubleValue(),
            ROUTE.originLat().doubleValue(), ROUTE.destLng().doubleValue(), ROUTE.destLat().doubleValue());
        assertEquals(direct, meter.read(id).distanceMeters());
        orders.interrupt(admin(), id, 5, "核对跳点");
        var bill = meter.read(id);
        assertEquals(5, bill.samples());
        assertEquals(5L, bill.lastSeq());
        assertEquals(direct, bill.distanceMeters());
        assertEquals(bill.amount(), orders.detail(passenger, id).get("amount"));
        assertEquals(bill, meter.read(id));
    }

    @Test
    void meterKeepsLongReturnTrip() {
        long id = startRide();
        var start = backdate(id);
        point(id, 2, false, start.plusSeconds(120));
        point(id, 3, true, start.plusSeconds(240));
        var traveled = meter.read(id).distanceMeters();
        assertTrue(traveled > 2500 && traveled < 2800);
        // 8084 已标记的模拟行程允许加速折返。
        db.update("INSERT INTO ride_simulations(order_id) VALUES (?)", id);
        point(id, 4, false, start.plusSeconds(241));
        point(id, 5, true, start.plusSeconds(242));
        assertEquals(2 * traveled, meter.read(id).distanceMeters(), 1.0);
    }

    @Test
    void interruptedRideStopsAtLastReceivedPointInsteadOfAdminReviewTime() {
        long id = startRide();
        var start = backdate(id);
        point(id, 2, false, start.plusSeconds(120));
        point(id, 3, true, start.plusSeconds(900));
        db.update("UPDATE t_driver_location SET accuracy_m=900 WHERE driver_id=? AND seq=3", driverId);
        orders.interrupt(admin(), id, 5, "失联后人工核实");
        var result = meter.read(id);
        assertEquals(120L, result.durationSeconds());
        assertEquals(2L, result.lastSeq());
        assertEquals(n("11.00"), result.amount());
        assertEquals("PAYMENT_REQUESTED", orders.detail(passenger, id).get("status"));
    }

    @Test
    void interruptedRideWithOnlyBoardingPointUsesBaseFare() {
        long id = startRide();
        backdate(id);
        orders.interrupt(admin(), id, 5, "刚上车即中止");
        var result = meter.read(id);
        assertEquals(1, result.samples());
        assertEquals(result.startedAt(), result.endedAt());
        assertEquals(0L, result.durationSeconds());
        assertEquals(0L, result.distanceMeters());
        assertEquals(n("10.00"), result.amount());
    }

    @Test
    void consecutiveFixesInOneMillisecondKeepSequenceOrder() {
        var ms = Instant.now().minusSeconds(1).truncatedTo(ChronoUnit.MILLIS);
        assertTrue(locations
            .upload(driverId,
                new LocationService.UploadCommand(null, 108.948874, 34.351068, 15, ms.plusNanos(800_000), 1))
            .accepted());
        var next = locations.upload(driverId,
            new LocationService.UploadCommand(null, 108.940174, 34.341568, 15, ms.plusNanos(900_000), 2));
        assertTrue(next.accepted(), next.reason());
        assertEquals(ms, work.get(driverId).lastFixAt());
        assertEquals("STALE", locations
            .upload(driverId, new LocationService.UploadCommand(null, 108.948874, 34.351068, 15, ms.minusMillis(1), 3))
            .reason());
    }

    @Test
    void interruptionIncludesLastFixWithoutRoundingIntoNextMillisecond() {
        long id = startRide();
        var received = backdate(id).plusSeconds(30).plusNanos(900_000);
        var repo = new LocationRepository(db, Clock.fixed(received, ZoneOffset.UTC));
        assertTrue(repo.insert(new LocationFix(driverId, Long.toString(id), city, ROUTE.destLng().doubleValue(),
            ROUTE.destLat().doubleValue(), 15, received, 2)));
        orders.interrupt(admin(), id, 5, "核对最后一次定位");
        assertEquals(2, meter.read(id).samples());
        assertEquals(received.toEpochMilli(),
            db.queryForObject("SELECT ended_ms FROM ride_trip_meter WHERE order_id=?", Long.class, id));
    }

    private long startRide() {
        online();
        long id = create(quote(ROUTE));
        for (var action : List.of("accept", "depart", "arrive", "start")) {
            orders.action(driver, id, action);
        }
        return id;
    }

    private Instant backdate(long id) {
        Instant start = Instant.now().minusSeconds(1800).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        db.update("UPDATE ride_trip_meter SET started_ms=? WHERE order_id=?", start.toEpochMilli(), id);
        return start;
    }

    private void point(long id, int seq, boolean origin, Instant received) {
        db.update("""
            INSERT INTO t_driver_location(driver_id,seq,order_id,lng,lat,accuracy_m,collected_at,received_at)
            VALUES(?,?,?,?,?,15,?,?)
            """, driverId, seq, Long.toString(id), origin ? ROUTE.originLng() : ROUTE.destLng(),
            origin ? ROUTE.originLat() : ROUTE.destLat(), Times.toDb(received), Times.toDb(received));
    }

    private AuthService.User admin() {
        var name = "meter_admin_" + driverId;
        auth.bootstrapAdmin(name, PASSWORD);
        return auth.find(db.queryForObject("SELECT id FROM ride_users WHERE username=?", Long.class, name));
    }

    @Test
    void pickupRequiresNearbyLocationAndConcurrentFinishesProduceOneFrozenBill() throws Exception {
        online();
        long id = create(quote(ROUTE));
        orders.action(driver, id, "accept");
        orders.action(driver, id, "depart");
        assertTrue(locations.upload(driverId, new LocationService.UploadCommand(Long.toString(id),
            ROUTE.destLng().doubleValue(), ROUTE.destLat().doubleValue(), 15, null, 2)).accepted());
        assertEquals(ErrorCode.DRIVER_TOO_FAR,
            assertThrows(BizException.class, () -> orders.action(driver, id, "arrive")).errorCode());
        assertTrue(locations.upload(driverId, new LocationService.UploadCommand(Long.toString(id),
            ROUTE.originLng().doubleValue(), ROUTE.originLat().doubleValue(), 15, null, 3)).accepted());
        orders.action(driver, id, "arrive");
        orders.action(driver, id, "start");
        assertTrue(locations.upload(driverId, new LocationService.UploadCommand(null, ROUTE.destLng().doubleValue(),
            ROUTE.destLat().doubleValue(), 15, null, 4)).accepted());
        var start = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> race(start, driver, id, "finish"));
            var second = pool.submit(() -> race(start, driver, id, "finish"));
            assertNotEquals(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        var reading = meter.read(id);
        assertEquals(3, reading.firstSeq());
        assertEquals(4, reading.lastSeq());
        assertEquals(2, reading.samples());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM fare_bills WHERE order_id=?", Integer.class, id));
        assertEquals(1L,
            orders.events(driver, id).stream().filter(event -> "finish".equals(event.get("action"))).count());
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
        for (String step : List.of("depart", "arrive", "start")) {
            orders.action(driver, id, step);
        }
        assertTrue(locations.upload(driverId, new LocationService.UploadCommand(Long.toString(id),
            ROUTE.destLng().doubleValue(), ROUTE.destLat().doubleValue(), 15, null, 2)).accepted());
        orders.action(driver, id, "finish");

        var reading = meter.read(id);
        assertNotNull(reading.endedAt());
        assertEquals(1, reading.ruleVersion());
        assertEquals(2, reading.samples());
        assertTrue(reading.distanceMeters() > 1000 && reading.distanceMeters() < 1500);
        assertEquals(
            n("10.00").add(reading.durationMinutes().multiply(n("0.5"))).setScale(2, java.math.RoundingMode.HALF_UP),
            reading.amount());
        rejected(403, () -> pricing.settleAndRequest(passenger, id, n("8"), n("20")));
        rejected(403, () -> pricing.settleAndRequest(other, id, n("8"), n("20")));
        rejected(409, () -> pricing.settle(driver, id, replacement, n("8"), n("20")));
        var bill = pricing.bill(passenger, id);
        var before = orders.detail(passenger, id);
        assertEquals("FINISHED", before.get("status"));
        assertEquals(reading.amount(), before.get("amount"));

        orders.action(driver, id, "request-payment");
        assertEquals(bill, pricing.settleAndRequest(driver, id, reading.distanceKm(), reading.durationMinutes()));
        rejected(409, () -> pricing.settleAndRequest(driver, id, n("8"), n("21")));
        rejected(409, () -> pricing.settleAndRequest(driver, id, n("9"), n("20")));
        rejected(403, () -> pricing.settleAndRequest(other, id, n("8"), n("20")));
        rejected(403, () -> pricing.bill(other, id));
        assertEquals(bill, pricing.bill(passenger, id));
        var after = orders.detail(passenger, id);
        assertEquals("PAYMENT_REQUESTED", after.get("status"));
        assertEquals(quote, after.get("quote_id"));
        assertEquals(n("19.00"), after.get("quoted_amount"));
        assertEquals(reading.amount(), after.get("amount"));
        assertEquals(reading.distanceKm(), after.get("actual_km"));
        assertEquals(reading.durationMinutes(), after.get("actual_minutes"));
        assertEquals(reading, meter.read(id));
        assertEquals(1L,
            orders.events(passenger, id).stream().filter(row -> "request-payment".equals(row.get("action"))).count());
        rejected(409, () -> orders.action(passenger, id, "pay"));
        rejected(403, () -> orders.action(other, id, "remind-payment"));
        rejected(403, () -> orders.action(passenger, id, "remind-payment"));
        orders.action(driver, id, "remind-payment");
        rejected(429, () -> orders.action(driver, id, "remind-payment"));
        assertEquals(2, db.queryForObject("""
            SELECT COUNT(*) FROM t_event_outbox WHERE aggregate_id=?
                AND event_type IN ('PAY_REQUEST','PAY_REMINDER')
            """, Integer.class, "order:" + id));
        assertEquals("PAYMENT_REQUESTED", orders.detail(passenger, id).get("status"));
    }
}
