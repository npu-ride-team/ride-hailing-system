package cn.npu.ride;

import java.math.BigDecimal;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.npu.ride.LoadProbe.Response;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 显式运行 tools/quality/load.ps1。独立 H2，临时端口，不接受外部目标。 */
@EnabledIfSystemProperty(named = "ride.load", matches = "true")
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"server.address=127.0.0.1", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.datasource.hikari.maximum-pool-size=16", "spring.data.redis.url=redis://127.0.0.1:1",
        "spring.data.redis.connect-timeout=100ms", "rh.map.amap.key=", "logging.level.root=ERROR",
        "logging.level.com.rh=ERROR"})
class LoadConsistencyIT extends CachedRouteFixture {
    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry env) {
        String name = "jdbc:h2:mem:load_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        env.add("spring.datasource.url", () -> name);
    }

    @LocalServerPort
    int port;
    @Autowired
    JdbcTemplate db;
    @Autowired
    AuthService auth;
    @Autowired
    DriverEligibilityService eligibility;
    @Autowired
    ObjectMapper json;

    private final int width = Integer.getInteger("ride.load.workers", 8);
    private final int rounds = Integer.getInteger("ride.load.rounds", 5);
    private final String password = UUID.randomUUID().toString();
    private final Map<Long, String> drivers = new LinkedHashMap<>();
    private final List<String> riders = new ArrayList<>();
    private String admin;
    private LoadProbe probe;

    @Test
    void simultaneousMutationsKeepOrdersAndAccountsConsistent() throws Exception {
        assertTrue(width >= 2 && width <= 12 && rounds >= 1 && rounds <= 20);
        try (var c = db.getDataSource().getConnection()) {
            assertTrue(c.getMetaData().getURL().startsWith("jdbc:h2:mem:load_"));
        }
        try (var client = new LoadProbe(port, width, json)) {
            probe = client;
            boolean passed = false;
            long measured = 0;
            try {
                System.out.println("LOAD preparing " + width + " passengers");
                for (int i = 0; i < width; i++) {
                    riders.add(account("PASSENGER", i));
                }
                multipleRiders(0);
                long start = System.nanoTime();
                for (int i = 1; i <= rounds; i++) {
                    multipleRiders(i);
                }
                measured = System.nanoTime() - start;

                System.out.println("LOAD preparing drivers and wallet");
                prepareDriversAndFunds();
                fullTrip(0);
                start = System.nanoTime();
                for (int i = 1; i <= rounds; i++) {
                    fullTrip(i);
                }
                measured += System.nanoTime() - start;
                audit(rounds + 1);
                passed = true;
            } finally {
                client.report(passed, rounds, measured / 1_000_000);
            }
        }
    }

    private String account(String role, int index) {
        String name = "load_" + role + "_" + index;
        if ("ADMIN".equals(role)) {
            auth.bootstrapAdmin(name, password);
        } else {
            auth.register(name, password, role);
        }
        return "Bearer " + auth.login(name, password).get("token");
    }

    private HttpRequest post(String token, String path, Map<String, ?> body) throws Exception {
        return probe.request("POST", path, token, body);
    }

    private JsonNode send(HttpRequest call) throws Exception {
        return probe.send(call).requireOk();
    }

    private HttpRequest create(String passenger) throws Exception {
        String route = cacheRoute(108.940174, 34.341568, 108.948, 34.334, 1500, 360);
        JsonNode quote =
            send(post(passenger, "order/quote", Map.of("routeId", route, "cityCode", "XIAN", "carType", "ECONOMY")));
        assertEquals(1000, quote.path("amountFen").asInt());
        return post(passenger, "order/add", Map.of("quoteId", quote.path("quoteId").asText(), "routeId", route,
            "carType", "ECONOMY", "originAddress", "测试起点", "destAddress", "测试终点"));
    }

    private HttpRequest cancel(String token, long order, int version) throws Exception {
        return post(token, "order/" + order + "/cancel", Map.of("expectedVersion", version));
    }

    private HttpRequest action(String driver, long order, String action, int version) throws Exception {
        return probe.request("PUT", "order", driver,
            Map.of("orderId", Long.toString(order), "action", action, "expectedVersion", version));
    }

    private int count(String sql, Object... args) {
        return db.queryForObject("SELECT COUNT(*) FROM " + sql, Integer.class, args);
    }

    private void multipleRiders(int round) throws Exception {
        var calls = new ArrayList<HttpRequest>();
        for (var token : riders) {
            calls.add(create(token));
        }
        var results = probe.race("create", round, calls, width, r -> false);
        assertEquals(width, count("ride_orders WHERE status='WAITING'"));
        var ids = new HashSet<Long>();
        for (int i = 0; i < width; i++) {
            long order = results.get(i).data().path("orderId").asLong();
            assertTrue(ids.add(order));
            assertEquals(1,
                count("ride_booking WHERE order_id=? AND passenger_id=?", order, auth.user(riders.get(i)).id()));
            assertEquals(1, count("t_dispatch_recovery WHERE order_id=?", order));
            send(cancel(riders.get(i), order, 1));
        }
        assertEquals(0, count("ride_orders WHERE status='WAITING'"));
    }

    private void prepareDriversAndFunds() throws Exception {
        admin = account("ADMIN", 0);
        send(post(admin, "finance/topups", Map.of("ownerId", auth.user(riders.getFirst()).id(), "amount",
            10 * (rounds + 1), "requestKey", "setup", "password", password)));
        for (int i = 0; i < width; i++) {
            String token = account("DRIVER", i);
            long id = auth.user(token).id();
            drivers.put(id, token);
            String plate = "陕B" + String.format(Locale.ROOT, "%05d", id);
            IdentityFixture.submit(db, id, plate, "ECONOMY");
            eligibility.approveAndBind(id, plate, "ECONOMY");
            send(probe.request("PUT", "finance/payout-account", token,
                Map.of("accountLabel", "load-test", "password", password)));
            send(probe.request("PUT", "city/setting", token,
                Map.of("cityCodes", List.of("XIAN"), "expectedVersion", 0)));
            fix(token, 1);
            send(probe.request("PUT", "driver-user-work-status", token,
                Map.of("workStatus", "ONLINE", "expectedVersion", 1)));
        }
    }

    private void fix(String token, int seq) throws Exception {
        assertTrue(
            send(post(token, "point/upload", Map.of("lng", 108.940174, "lat", 34.341568, "seq", seq, "accuracyM", 20)))
                .path("accepted").asBoolean());
    }

    private long assigned(long order) {
        return db.queryForObject("""
            SELECT driver_id FROM t_dispatch_task WHERE order_id=? AND active_flag=1 AND status='PUSHED'
            """, Long.class, Long.toString(order));
    }

    private static boolean notOffered(Response r) {
        return r.status() == 403 && r.code().equals("RESOURCE_NOT_OWNED");
    }

    private void cancelVsAccept(int round, String passenger) throws Exception {
        long id = send(create(passenger)).path("orderId").asLong();
        var attempts = List.of(action(drivers.get(assigned(id)), id, "ACCEPT", 1), cancel(passenger, id, 1));
        // 取消先提交时，司机可能还未读到有效派单，也可能已进入订单锁。
        // 订单已取消时不能以“已被其他司机接走”响应，避免掩盖状态翻译错误。
        var responses = probe.race("acceptOrCancel", round, attempts, 1, r -> notOffered(r)
            || r.status() == 409 && Set.of("ORDER_STATE_CONFLICT", "VERSION_CONFLICT").contains(r.code()));
        boolean accepted = responses.getFirst().ok();
        if (accepted) {
            assertEquals(409, responses.getLast().status(), "乘客仍有本单权限，但旧版本不能再取消");
        } else {
            assertFalse(responses.getFirst().message().contains("接走"), "取消的订单不能误报为已接走");
        }
        assertEquals(1,
            count("ride_orders WHERE id=? AND version=2 AND status=?", id, accepted ? "ACCEPTED" : "CANCELLED"));
        assertEquals(1, count("ride_events WHERE order_id=? AND action IN ('accept','cancel')", id));
        if (accepted) {
            send(cancel(passenger, id, 2));
        }
        assertEquals(0, count("t_dispatch_task WHERE order_id=? AND active_flag=1", Long.toString(id)));
    }

    // /api/order 先检查派单归属。另走同一订单域的动作接口，覆盖先取订单行锁再校验候选人的路径。
    private void competeForOrderLock(int round, String passenger) throws Exception {
        long order = send(create(passenger)).path("orderId").asLong();
        long selected = assigned(order);
        String url = "orders/" + order + "/accept";
        var attempts = new ArrayList<HttpRequest>();
        for (String driver : drivers.values()) {
            attempts.add(post(driver, url, Map.of()));
        }
        var replies = probe.race("acceptLocked", round, attempts, 1,
            r -> r.status() == 409 && Set.of("该派单不属于当前司机或已过期", "订单已被接走或状态已变化").contains(r.message()));
        var winner = replies.get(new ArrayList<>(drivers.keySet()).indexOf(selected)).requireOk();
        assertEquals(selected, winner.path("driver_id").asLong());
        var retry = post(drivers.get(selected), url, Map.of());
        probe.replay("acceptReplay", round, retry, "id");
        assertEquals(1,
            count("ride_orders WHERE id=? AND driver_id=? AND version=2 AND status='ACCEPTED'", order, selected));
        assertEquals(1, count("ride_events WHERE order_id=? AND action='accept'", order));
        var other = drivers.entrySet().stream().filter(e -> e.getKey() != selected).findFirst().orElseThrow();
        assertTrue(notOffered(probe.send(action(other.getValue(), order, "DEPART_PICKUP", 2))));
        send(cancel(passenger, order, 2));
    }

    private void fullTrip(int round) throws Exception {
        System.out.println("LOAD full trip " + round + "/" + rounds);
        String passenger = riders.getFirst();
        int seq = round * 2 + 2;
        for (var token : drivers.values()) {
            fix(token, seq);
        }
        cancelVsAccept(round, passenger);
        competeForOrderLock(round, passenger);
        var created = probe.replay("createReplay", round, create(passenger), "orderId");
        long order = created.getFirst().data().path("orderId").asLong();
        long driverId = assigned(order);
        String driver = drivers.get(driverId);
        var attempts = new ArrayList<HttpRequest>();
        for (var token : drivers.values()) {
            attempts.add(action(token, order, "ACCEPT", 1));
        }
        var result = probe.race("accept", round, attempts, 1, LoadConsistencyIT::notOffered);
        assertTrue(result.get(new ArrayList<>(drivers.keySet()).indexOf(driverId)).ok());
        assertEquals(1, count("ride_orders WHERE id=? AND driver_id=? AND status='ACCEPTED'", order, driverId));
        assertEquals(1, count("ride_events WHERE order_id=? AND action='accept'", order));

        send(action(driver, order, "DEPART_PICKUP", 2));
        send(action(driver, order, "ARRIVE_PICKUP", 3));
        send(action(driver, order, "BOARD", 4));
        assertTrue(send(post(driver, "point/upload",
            Map.of("orderId", Long.toString(order), "lng", 108.948, "lat", 34.334, "seq", seq + 1, "accuracyM", 20)))
            .path("accepted").asBoolean());
        send(action(driver, order, "ARRIVE_DEST", 5));
        send(action(driver, order, "REQUEST_PAY", 6));
        assertEquals(1, count("fare_bills WHERE order_id=? AND amount=10", order));
        financialRaces(round, order, passenger, driver);
    }

    private void financialRaces(int round, long order, String passenger, String driver) throws Exception {
        String base = "finance/orders/" + order;
        probe.replay("payReplay", round, post(passenger, base + "/payments",
            Map.of("requestKey", "pay", "channel", "BALANCE", "outcome", "SUCCESS")), "id");
        assertEquals(1, count("money_payments WHERE order_id=? AND status='SUCCESS' AND amount=10", order));
        assertEquals(1, count("ride_events WHERE order_id=? AND action='PAYMENT_CONFIRMED'", order));

        probe.replay("refundReplay", round, post(admin, base + "/refunds",
            Map.of("amount", 2, "reason", "重复退款", "password", password, "requestKey", "refund")), "id");
        var refunds = new ArrayList<HttpRequest>();
        var withdrawals = new ArrayList<HttpRequest>();
        for (int i = 0; i < width; i++) {
            refunds.add(post(admin, base + "/refunds",
                Map.of("amount", 5, "reason", "可退额竞争", "password", password, "requestKey", "extra-" + i)));
            // 车费 10 元，累计退款 7 元，司机扣除平台 20% 后剩 2.40 元。
            withdrawals.add(post(driver, "finance/withdrawals", Map.of("amount", new BigDecimal("2.40"), "accountLabel",
                "load-test", "password", password, "requestKey", "withdraw-" + order + "-" + i)));
        }
        probe.race("refundLimit", round, refunds, 1, r -> r.status() == 409 && r.message().contains("退款超过剩余可退金额"));
        assertEquals(2, count("money_refunds WHERE order_id=? AND status='SUCCESS'", order));
        assertEquals(2, count("ride_refund_receipt WHERE order_id=?", order));
        probe.race("withdrawLimit", round, withdrawals, 1, r -> r.status() == 409 && r.message().contains("可提现金额不足"));
        assertEquals(0,
            count("money_wallets w JOIN ride_users u ON u.id=w.owner_id WHERE u.role='DRIVER' AND w.balance<>0"));
        assertEquals(round + 1, count("money_withdrawals WHERE status='PENDING' AND amount=2.40"));
    }

    private void audit(int trips) {
        assertEquals(trips * (width + 3), count("ride_orders"));
        assertEquals(trips * (width + 2), count("ride_orders WHERE status='CANCELLED'"));
        assertEquals(trips, count("ride_orders WHERE status='PAID' AND amount=10"));
        assertEquals(0, count("t_dispatch_task WHERE active_flag=1"));
        assertEquals(trips, count("money_payments"));
        assertEquals(0, count("money_payments p JOIN ride_orders o ON p.order_id=o.id WHERE o.status<>'PAID'"));
        assertEquals(trips * 2, count("money_refunds"));
        assertEquals(trips, count("money_payment_splits WHERE platform_amount=2 AND driver_amount=8"));
        assertEquals(trips, count("money_refund_splits WHERE platform_amount=0.40 AND driver_amount=1.60"));
        assertEquals(trips, count("money_refund_splits WHERE platform_amount=1 AND driver_amount=4"));
        assertEquals(trips, count("money_withdrawals"));
        for (var kind : List.of("PAYMENT", "INCOME", "WITHDRAW_HOLD")) {
            assertEquals(trips, count("money_ledger WHERE kind=?", kind));
        }
        for (var kind : List.of("REFUND_DEBIT", "REFUND_CREDIT")) {
            assertEquals(trips * 2, count("money_ledger WHERE kind=?", kind));
        }
        assertEquals(0, count("""
            money_wallets w WHERE w.balance<0 OR w.balance<>(
              SELECT COALESCE(SUM(delta),0) FROM money_ledger l WHERE l.owner_id=w.owner_id)
            """));
        var balance = db.queryForObject("SELECT SUM(balance) FROM money_wallets", BigDecimal.class);
        assertEquals(0, balance.compareTo(BigDecimal.valueOf(7L * trips)));
    }
}
