package cn.npu.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** Offline migration from an isolated copy of the original monolith to an empty pricing database. */
class LegacyFareImport {
    static void run() throws Exception {
        String legacy = required("LEGACY_DB_URL");
        String destination = required("DB_URL");
        if (legacy.equals(destination)) {
            throw new IllegalArgumentException("Use separate source and destination databases");
        }
        JdbcTemplate source = database(legacy, "LEGACY_DB_USER", "LEGACY_DB_PASSWORD");
        JdbcTemplate target = database(destination, "DB_USER", "DB_PASSWORD");
        new PricingSchema(target);
        copy(source, target);
        System.out.println("Imported historical cities, rules, quotes and bills. All stored totals matched.");
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " required");
        }
        return value;
    }

    private static JdbcTemplate database(String url, String userKey, String passKey) {
        String user = System.getenv().getOrDefault(userKey, "sa");
        String password = System.getenv().getOrDefault(passKey, "");
        return new JdbcTemplate(new DriverManagerDataSource(url, user, password));
    }

    static void copy(JdbcTemplate source, JdbcTemplate target) {
        var tx = new TransactionTemplate(new DataSourceTransactionManager(target.getDataSource()));
        tx.executeWithoutResult(status -> {
            if (target.queryForObject("SELECT COUNT(*) FROM pricing_city", Long.class) != 0) {
                throw new IllegalStateException("Import requires an empty pricing database");
            }
            Map<Long, Fares.Rule> rates = new HashMap<>();
            source.query("SELECT * FROM fare_cities",
                (RowCallbackHandler)r -> target.update("INSERT INTO pricing_city(code,name,enabled) VALUES (?,?,?)",
                    r.getString("code"), r.getString("name"), r.getBoolean("enabled")));
            source.query("SELECT * FROM fare_rules", (RowCallbackHandler)r -> {
                long id = r.getLong("id");
                Fares.Rule rule = new Fares.Rule("legacy-" + id, r.getString("city_code"), r.getString("vehicle_type"),
                    r.getInt("version"), fen(r.getBigDecimal("base_amount")),
                    r.getBigDecimal("included_km").movePointRight(3).longValueExact(), fen(r.getBigDecimal("per_km")),
                    fen(r.getBigDecimal("per_minute")));
                rates.put(id, rule);
                target.update(
                    """
                        INSERT INTO pricing_rule(id,city_code,vehicle_type,rule_version,base_fen,included_meters,per_km_fen,per_minute_fen)
                        VALUES (?,?,?,?,?,?,?,?)
                        """,
                    rule.id(), rule.cityCode(), rule.vehicleType(), rule.ruleVersion(), rule.baseFen(),
                    rule.includedMeters(), rule.perKmFen(), rule.perMinuteFen());
            });
            importDocuments(source, target, rates, false);
            importDocuments(source, target, rates, true);
        });
    }

    private static long fen(BigDecimal yuan) {
        return yuan.movePointRight(2).longValueExact();
    }

    private static void importDocuments(JdbcTemplate source, JdbcTemplate target, Map<Long, Fares.Rule> rules,
        boolean bill) {
        source.query(bill ? "SELECT * FROM fare_bills" : "SELECT * FROM fare_quotes", (RowCallbackHandler)r -> {
            String id = r.getString("id");
            Fares.Rule rate = rules.get(r.getLong("rule_id"));
            if (rate == null) {
                throw new IllegalStateException("Missing historical rule for " + id);
            }
            BigDecimal km = r.getBigDecimal("distance_km");
            BigDecimal minutes = r.getBigDecimal("duration_minutes");
            long meters = km.movePointRight(3).longValueExact();
            long seconds = minutes.multiply(BigDecimal.valueOf(60)).setScale(0, RoundingMode.HALF_UP).longValueExact();
            BigDecimal distance = BigDecimal.valueOf(Math.max(0, meters - rate.includedMeters()), 3)
                .multiply(BigDecimal.valueOf(rate.perKmFen()));
            BigDecimal time = minutes.multiply(BigDecimal.valueOf(rate.perMinuteFen()));
            long variable = distance.add(time).setScale(0, RoundingMode.HALF_UP).longValueExact();
            long distanceFen = distance.setScale(0, RoundingMode.HALF_UP).longValueExact();
            long timeFen = variable - distanceFen;
            long total = rate.baseFen() + variable;
            if (fen(r.getBigDecimal("amount")) != total) {
                throw new IllegalStateException("Historical total differs for " + id);
            }
            if (bill) {
                target.update("""
                    INSERT INTO pricing_bill(id,order_id,quote_id,measurement_ref,distance_meters,duration_seconds,
                        base_fen,distance_fen,time_fen,amount_fen) VALUES (?,?,?,?,?,?,?,?,?,?)
                    """, id, r.getLong("order_id"), r.getString("quote_id"), "legacy-bill-" + id, meters, seconds,
                    rate.baseFen(), distanceFen, timeFen, total);
            } else {
                target.update("""
                    INSERT INTO pricing_quote(id,passenger_id,route_id,rule_id,distance_meters,duration_seconds,
                        base_fen,distance_fen,time_fen,amount_fen,expires_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)
                    """, id, r.getLong("owner_id"), r.getString("route_id"), rate.id(), meters, seconds, rate.baseFen(),
                    distanceFen, timeFen, total, r.getTimestamp("expires_at").toInstant().toEpochMilli());
            }
            // Preserve original fractions and timestamps. The presentation contract exposes whole seconds.
            target.update("""
                INSERT INTO pricing_import_evidence(doc_kind,doc_id,distance_km,duration_minutes,created_epoch_ms)
                VALUES (?,?,?,?,?)
                """, bill ? "BILL" : "QUOTE", id, km, minutes, r.getTimestamp("created_at").toInstant().toEpochMilli());
        });
    }
}
