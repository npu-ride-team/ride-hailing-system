package cn.npu.ride;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rh.common.id.Ulid;
import com.rh.dispatch.domain.service.CitySettingService;
import com.rh.dispatch.domain.service.DispatchEngine;
import com.rh.dispatch.domain.service.LocationService;
import com.rh.dispatch.domain.service.WorkStatusService;
import com.rh.map.domain.model.RouteRecord;
import com.rh.map.infra.persistence.RouteCacheRepository;

import cn.npu.ride.integration.BookingService;
import cn.npu.ride.integration.LocalOrderPort;

import static cn.npu.ride.ApiError.require;

/** 由本机演示启动器单独加载。不会打进应用 JAR。 */
@RestController
@ConditionalOnProperty(name = "ride.demo.lab", havingValue = "true")
public class DemoLab {
    @Autowired
    JdbcTemplate db;
    @Autowired
    AuthService auth;
    @Autowired
    ServiceAreas areas;
    @Autowired
    DriverEligibilityService eligibility;
    @Autowired
    LocationService location;
    @Autowired
    CitySettingService settings;
    @Autowired
    WorkStatusService work;
    @Autowired
    RouteCacheRepository routes;
    @Autowired
    BookingService bookings;
    @Autowired
    LocalOrderPort port;
    @Autowired
    DispatchEngine engine;
    @Autowired
    FinanceService finance;
    @Autowired
    TripExtras extras;
    final Map<String, String> tokens = new HashMap<>();
    @Autowired
    OrderService orders;
    @Autowired
    DriverPresence presence;
    final List<String> drivers = new ArrayList<>();
    final List<AuthService.User> riders = new ArrayList<>();
    String city;
    double x, y;
    long seq;
    int next;
    final Map<Long, Integer> phase = new LinkedHashMap<>();
    final Map<Long, String> scenes = new HashMap<>();
    final List<String> feed = new ArrayList<>();

    void sample(String d, String id, double f) {
        var result = location.upload(d,
            new LocationService.UploadCommand(id, x + .008 * f, y + .008 * f, 10, Instant.now(), ++seq));
        require(result.accepted(), 409, "模拟定位未接收 " + result.reason());
    }

    void setup(String code, int cars, int users) {
        require(phase.isEmpty(), 409, "请先结束本轮演示");
        for (String d : drivers) {
            work.goOffline(d, null);
        }
        drivers.clear();
        tokens.clear();
        riders.clear();
        feed.clear();
        next = 0;
        var area = areas.one(code);
        require(area.open() && area.carTypes().contains("ECONOMY"), 400, "请选择已开通经济型的城市");
        city = code;
        x = area.lng();
        y = area.lat();
        for (int i = 0; i < cars; i++) {
            String user = "car" + System.nanoTime(), password = UUID.randomUUID().toString();
            long id = auth.register(user, password, "DRIVER").id();
            tokens.put("" + id, "Bearer " + auth.login(user, password).get("token"));
            String plate = "陕B" + String.format("%05d", id), d = "" + id;
            IdentityFixture.submit(db, id, plate, "ECONOMY", city);
            eligibility.approveAndBind(id, plate, "ECONOMY");
            settings.setOperatingCities(d, List.of(code), 0L);
            sample(d, null, i * .3);
            work.goOnline(d, null);
            presence.open(d);
            drivers.add(d);
        }
        for (int i = 0; i < users; i++) {
            riders.add(auth.register("guest" + System.nanoTime(), UUID.randomUUID().toString(), "PASSENGER"));
        }
    }

    void create(String scene) {
        if (next >= riders.size()) {
            return;
        }
        var p = riders.get(next);
        String route = routes.upsertAndGetId(new RouteRecord(Ulid.newId("rt"), UUID.randomUUID().toString(), x, y,
            x + .008, y + .008, "0", 1500, 360, "[[" + x + "," + y + "],[" + (x + .008) + "," + (y + .008) + "]]",
            "AMAP", Instant.now().plusSeconds(3600)));
        var q = bookings.quote(p, route, city, "ECONOMY");
        var b = new BookingService.Booking((String)q.get("quoteId"), route, "ECONOMY", "演示起点", "演示终点");
        long id = bookings.create(p, "demo-" + p.id(), b).id();
        next++;
        phase.put(id, 0);
        scenes.put(id, scene);
        if (scene.equals("race")) {
            var idle = drivers.stream().filter(d -> work.get(d).workStatus().name().equals("ONLINE")).limit(2).toList();
            if (idle.size() == 2) {
                var results = idle.stream().map(d -> java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        extras.claim(tokens.get(d), id, 1);
                        return true;
                    } catch (ApiError.Failure conflict) {
                        if (conflict.status != 409) {
                            throw conflict;
                        }
                        return false;
                    }
                })).toList();
                long won = results.stream().filter(java.util.concurrent.CompletableFuture::join).count();
                require(won == 1, 409, "并发接单结果异常");
                feed.add("#" + id + " 两位司机并发抢单，一位成功，一位收到状态冲突");
                return;
            }
        }
        try {
            bookings.dispatch(p, id);
        } catch (com.rh.common.error.BizException e) {
            if (e.errorCode() != com.rh.common.error.ErrorCode.NO_DRIVER_AVAILABLE) {
                throw e;
            }
        }
        feed.add("#" + id + " 已发单");
    }

    void step(long id, boolean stop) {
        var o = db.queryForMap("SELECT * FROM ride_orders WHERE id=?", id);
        String oid = "" + id, d = "" + o.get("driver_id"), scene = scenes.get(id);
        int n = phase.get(id);
        long version = ((Number)o.get("version")).longValue();
        var p = auth.find((long)o.get("passenger_id"));
        String status = (String)o.get("status");
        if (status.equals("WAITING")) {
            if (stop || scene.equals("cancel") || n > 16) {
                orders.cancel(p, id, version, "演示结束");
                phase.remove(id);
                feed.add("#" + id + " 取消");
                return;
            }
            var tasks = db.queryForList("SELECT * FROM t_dispatch_task WHERE order_id=? AND active_flag=1", oid);
            phase.put(id, n + 1);
            if (tasks.isEmpty()) {
                return;
            }
            var t = tasks.getFirst();
            d = (String)t.get("driver_id");
            if (scene.equals("retry") && n == 0) {
                engine.reject(d, (String)t.get("attempt_id"), "DRIVER_REJECT");
                feed.add("#" + id + " 拒单，重新匹配");
                return;
            }
            port.perform(oid, d, "DRIVER", "ACCEPT", version);
            feed.add("#" + id + " 司机 " + d + " 接单");
            return;
        }
        switch (status) {
            case "ACCEPTED" -> port.perform(oid, d, "DRIVER", "DEPART_PICKUP", version);
            case "PICKING_UP" -> {
                sample(d, oid, 0);
                port.perform(oid, d, "DRIVER", "ARRIVE_PICKUP", version);
            }
            case "ARRIVED" -> {
                sample(d, oid, 0);
                port.perform(oid, d, "DRIVER", "BOARD", version);
                phase.put(id, 0);
            }
            case "IN_PROGRESS" -> {
                if (scene.equals("network") && n == 0 && !stop) {
                    phase.put(id, 1);
                    feed.add("#" + id + " 暂停一次上报");
                    return;
                }
                if (n < 4 && !stop) {
                    sample(d, oid, (n + 1) * .2);
                    phase.put(id, n + 1);
                    return;
                }
                sample(d, oid, 1);
                port.perform(oid, d, "DRIVER", "ARRIVE_DEST", version);
            }
            case "FINISHED" -> port.perform(oid, d, "DRIVER", "REQUEST_PAY", version);
            case "PAYMENT_REQUESTED" -> {
                if (scene.equals("pay") && !stop) {
                    finance.pay(p, id, "fail-" + id, "ALIPAY", "FAILURE");
                    scenes.put(id, "normal");
                    feed.add("#" + id + " 支付失败，下轮重试");
                    return;
                }
                finance.pay(p, id, "ok-" + id, "ALIPAY", "SUCCESS");
                phase.remove(id);
                feed.add("#" + id + " 支付成功");
            }
            default -> phase.remove(id);
        }
    }

    @PostMapping("/lab/{cmd}")
    public synchronized Object run(@RequestHeader("Host") String host, @RequestHeader("Origin") String origin,
        @PathVariable String cmd, @RequestParam(defaultValue = "XIAN") String code,
        @RequestParam(defaultValue = "2") int cars, @RequestParam(defaultValue = "3") int users,
        @RequestParam(defaultValue = "normal") String scene, @RequestParam(defaultValue = "false") boolean issue)
        throws Exception {
        require(host.equals("127.0.0.1:8085") && origin.equals("http://" + host), 403, "仅限本机演示");
        try (var c = db.getDataSource().getConnection()) {
            require(c.getMetaData().getURL().equals("jdbc:h2:mem:ride_lab"), 403, "仅限临时库");
        }
        if (cmd.equals("session")) {
            return auth.login("labadmin", System.getenv("RIDE_ADMIN_PASSWORD"));
        }
        if (cmd.equals("start")) {
            require(cars >= 0 && cars <= 10 && users >= 1 && users <= 30, 400, "超出演示规模");
            setup(code, cars, users);
        }
        boolean stop = cmd.equals("stop");
        if (cmd.equals("tick") || stop) {
            for (String driver : drivers) {
                presence.heartbeat(driver);
                var current = work.get(driver);
                if (current.workStatus().name().equals("ONLINE")
                    && (current.lastFixAt() == null || current.lastFixAt().isBefore(Instant.now().minusSeconds(30)))) {
                    sample(driver, null, 0);
                }
            }
            for (long id : List.copyOf(phase.keySet())) {
                step(id, stop);
            }
            if (issue && !stop && (!scene.equals("race") || phase.isEmpty())) {
                create(scene);
            }
        }
        return Map.of("issued", next, "active", phase.size(), "feed", feed, "total", riders.size());
    }
}
