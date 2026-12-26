package cn.npu.pricing;

import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.npu.pricing.Fares.City;
import static cn.npu.pricing.Fares.CityInfo;
import static cn.npu.pricing.PricingError.check;

@Component
class CityRegistry {
    // The committed enabled flag changes only when a check succeeds. Expired checks
    // cease to affect both reads and writes, even after a process dies mid-request.
    private static final String SELECT_CITY = """
        SELECT c.code, c.name, c.enabled, s.city_code IS NOT NULL AS checking
        FROM pricing_city c
        LEFT JOIN pricing_city_stop_check s
          ON s.city_code = c.code AND s.expires_at > CURRENT_TIMESTAMP(3)
        """;
    private static final RowMapper<CityInfo> CITY = (row, index) -> {
        boolean checking = row.getBoolean("checking");
        boolean enabled = row.getBoolean("enabled") && !checking;
        String status = checking ? "CHECKING" : (enabled ? "ENABLED" : "DISABLED");
        return new CityInfo(row.getString("code"), row.getString("name"), enabled, status);
    };

    private final JdbcTemplate db;
    private final TransactionTemplate writes;
    private final Peers peers;
    private final int leaseSeconds;

    CityRegistry(JdbcTemplate db, TransactionTemplate writes, Peers peers,
        @Value("${d.city-stop-lease-seconds}") int leaseSeconds) {
        if (leaseSeconds <= 0) {
            throw new IllegalArgumentException("City stop lease must be positive");
        }
        this.db = db;
        this.writes = writes;
        this.peers = peers;
        this.leaseSeconds = leaseSeconds;
    }

    List<CityInfo> list(boolean admin, int page, int size, String sort, String search) {
        String visible = admin ? "" : " AND c.enabled = TRUE AND s.city_code IS NULL";
        String order = switch (sort) {
            case "code" -> "c.code";
            case "name" -> "c.name, c.code";
            default -> throw new PricingError(400, "排序字段无效");
        };
        // Treat underscores in city codes as literal characters, never as LIKE wildcards.
        return db.query(SELECT_CITY + """
            WHERE (LOCATE(UPPER(?), UPPER(c.code)) > 0 OR LOCATE(UPPER(?), UPPER(c.name)) > 0)
            """ + visible + " ORDER BY " + order + " LIMIT ? OFFSET ?", CITY, search, search, size, page * size);
    }

    CityInfo get(String code, boolean lock) {
        String sql = SELECT_CITY + " WHERE c.code = ?" + (lock ? " FOR UPDATE" : "");
        var rows = db.query(sql, CITY, code);
        check(!rows.isEmpty(), 404, "城市不存在");
        return rows.get(0);
    }

    City save(City city) {
        String token = writes.execute(tx -> prepare(city));
        if (token == null) {
            return city;
        }

        try {
            check(peers.occupancy(city.code()).empty(), 409, "城市仍有订单、司机或车辆占用");
            writes.executeWithoutResult(tx -> finish(city, token));
        } catch (RuntimeException failure) {
            // Never release a different instance's newer check.
            db.update("DELETE FROM pricing_city_stop_check WHERE city_code=? AND token=?", city.code(), token);
            throw failure;
        }
        return city;
    }

    private String prepare(City city) {
        var rows =
            db.queryForList("SELECT enabled FROM pricing_city WHERE code=? FOR UPDATE", Boolean.class, city.code());
        if (rows.isEmpty()) {
            db.update("INSERT INTO pricing_city(code,name,enabled) VALUES (?,?,?)", city.code(), city.name(),
                city.enabled());
            return null;
        }
        // The city row serializes edits. Avoid DELETE on a missing key, which can
        // lock an InnoDB index gap shared with checks for unrelated cities.
        var checks = db.queryForList("""
            SELECT expires_at > CURRENT_TIMESTAMP(3) FROM pricing_city_stop_check WHERE city_code=?
            """, Boolean.class, city.code());
        if (!checks.isEmpty()) {
            check(!checks.get(0), 409, "城市正在核验停用，请稍后重试");
            db.update("DELETE FROM pricing_city_stop_check WHERE city_code=?", city.code());
        }
        if (!rows.get(0) || city.enabled()) {
            update(city);
            return null;
        }
        requireNoBookings(city.code());
        String token = UUID.randomUUID().toString();
        db.update("""
            INSERT INTO pricing_city_stop_check(city_code, token, expires_at)
            VALUES (?, ?, TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(3)))
            """, city.code(), token, leaseSeconds);
        return token;
    }

    private void finish(City city, String token) {
        get(city.code(), true);
        requireNoBookings(city.code());
        int owned = db.update("""
            DELETE FROM pricing_city_stop_check
            WHERE city_code=? AND token=? AND expires_at > CURRENT_TIMESTAMP(3)
            """, city.code(), token);
        check(owned == 1, 409, "停用核验已失效，请刷新城市状态");
        update(city);
    }

    private void requireNoBookings(String code) {
        int pending =
            db.queryForObject("SELECT COUNT(*) FROM pricing_booking_guard WHERE city_code=?", Integer.class, code);
        check(pending == 0, 409, "城市有正在创建的订单");
    }

    private void update(City city) {
        db.update("UPDATE pricing_city SET name=?, enabled=? WHERE code=?", city.name(), city.enabled(), city.code());
    }
}
