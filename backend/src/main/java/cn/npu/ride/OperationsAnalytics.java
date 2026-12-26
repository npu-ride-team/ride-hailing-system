package cn.npu.ride;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rh.common.time.Times;
import com.rh.dispatch.domain.model.LocationFix;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

@RestController
@RequestMapping("/api/operations")
@Transactional(readOnly = true)
public class OperationsAnalytics {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final ServiceAreas areas;
    private final FinanceRevenue revenue;
    private final Clock clock;

    public OperationsAnalytics(JdbcTemplate db, AuthService auth, ServiceAreas areas, FinanceRevenue revenue,
        Clock clock) {
        this.db = db;
        this.auth = auth;
        this.areas = areas;
        this.revenue = revenue;
        this.clock = clock;
    }

    @GetMapping("/business")
    public Object business(@RequestHeader(value = "Authorization", required = false) String token,
        @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        role(auth.user(token), "ADMIN");
        var today = Times.today(clock);
        if (to == null) {
            to = today;
        }
        if (from == null) {
            from = to.minusDays(6);
        }
        require(from.getYear() >= 1001 && !to.isAfter(today) && !from.isAfter(to) && !from.plusDays(30).isBefore(to),
            400, "请选择截至今天、不超过 31 天的日期范围");
        return Map.of("from", from, "to", to, "today", today, "rows", revenue.business(from, to), "asOf",
            clock.instant());
    }

    // 仅向管理端返回区域中心和计数，不下发用户编号、路线、订单地址或精确位置。
    record Grid(int east, int north) {
    }

    record Cell(int east, int north, double lng, double lat, int idle, int busy, int waiting) {
    }

    @GetMapping("/supply")
    public Object supply(@RequestHeader(value = "Authorization", required = false) String token,
        @RequestParam String city) {
        role(auth.user(token), "ADMIN");
        return snapshot(city);
    }

    Map<String, Object> snapshot(String city) {
        var area = areas.one(city);
        require(area.lng() != null && area.lat() != null, 400, "请先配置城市运营范围");
        var now = clock.instant();
        var cells = new LinkedHashMap<Grid, int[]>();
        int[] excluded = {0, 0};
        double xScale = 111.32 * Math.cos(Math.toRadians(area.lat()));
        db.query("""
            SELECT last_lng,last_lat,work_status,last_fix_at,
              (SELECT accuracy_m FROM t_driver_location l WHERE l.driver_id=w.driver_id
               ORDER BY seq DESC LIMIT 1) AS accuracy
            FROM t_driver_work_status w
            WHERE work_status IN ('ONLINE','BUSY') AND LOCATE(?,operating_city_codes)>0
            """, rs -> {
            var fix = Times.fromDb(rs.getObject("last_fix_at", java.time.LocalDateTime.class));
            if (fix == null || fix.isBefore(now.minusSeconds(60)) || fix.isAfter(now.plusSeconds(5))
                || !LocationFix.usable(rs.getObject("accuracy", Integer.class)) || rs.getObject(1) == null
                || rs.getObject(2) == null) {
                excluded[0]++;
                return;
            }
            double x = (rs.getDouble(1) - area.lng()) * xScale, y = (rs.getDouble(2) - area.lat()) * 111.32;
            if (Math.hypot(x, y) * 1000 > area.radius()) {
                excluded[0]++;
                return;
            }
            Grid g = new Grid((int)Math.round(x), (int)Math.round(y));
            cells.computeIfAbsent(g, k -> new int[3])["ONLINE".equals(rs.getString(3)) ? 0 : 1]++;
        }, "\"" + area.code() + "\"");
        db.query("""
            SELECT origin_lng,origin_lat FROM ride_orders WHERE city=? AND status='WAITING'
            """, rs -> {
            if (rs.getObject(1) == null || rs.getObject(2) == null) {
                excluded[1]++;
                return;
            }
            double x = (rs.getDouble(1) - area.lng()) * xScale, y = (rs.getDouble(2) - area.lat()) * 111.32;
            if (Math.hypot(x, y) * 1000 > area.radius()) {
                excluded[1]++;
                return;
            }
            Grid g = new Grid((int)Math.round(x), (int)Math.round(y));
            cells.computeIfAbsent(g, k -> new int[3])[2]++;
        }, area.name());
        var rows = new ArrayList<Cell>();
        cells.forEach((g, n) -> rows.add(
            new Cell(g.east, g.north, area.lng() + g.east / xScale, area.lat() + g.north / 111.32, n[0], n[1], n[2])));
        return Map.of("asOf", now, "area", area, "cells", rows, "excludedDrivers", excluded[0], "excludedOrders",
            excluded[1]);
    }
}
