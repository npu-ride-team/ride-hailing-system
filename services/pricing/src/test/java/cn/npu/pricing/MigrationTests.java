package cn.npu.pricing;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MigrationTests {
    private JdbcTemplate emptyDatabase() {
        return new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
    }

    private JdbcTemplate oldDatabase(long amountFen) {
        var db = emptyDatabase();
        db.execute("CREATE TABLE fare_cities(code VARCHAR(20),name VARCHAR(40),enabled BOOLEAN)");
        db.execute(
            "CREATE TABLE fare_rules(id BIGINT,city_code VARCHAR(20),vehicle_type VARCHAR(20),version INT,base_amount DECIMAL(12,2),included_km DECIMAL(10,2),per_km DECIMAL(12,2),per_minute DECIMAL(12,2))");
        db.execute(
            "CREATE TABLE fare_quotes(id VARCHAR(36),owner_id BIGINT,route_id VARCHAR(120),rule_id BIGINT,distance_km DECIMAL(10,2),duration_minutes DECIMAL(10,2),amount DECIMAL(16,2),expires_at TIMESTAMP,created_at TIMESTAMP)");
        db.execute(
            "CREATE TABLE fare_bills(id VARCHAR(36),order_id BIGINT,quote_id VARCHAR(36),rule_id BIGINT,distance_km DECIMAL(10,2),duration_minutes DECIMAL(10,2),amount DECIMAL(16,2),created_at TIMESTAMP)");
        db.update("INSERT INTO fare_cities VALUES ('XIAN','西安',TRUE)");
        db.update("INSERT INTO fare_rules VALUES (1,'XIAN','STANDARD',1,10,3,2,0.10)");
        db.update("INSERT INTO fare_quotes VALUES ('q',2,'r',1,5,10,15,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        db.update("INSERT INTO fare_bills VALUES ('b',43,'q',1,7,20.01,?,CURRENT_TIMESTAMP)",
            java.math.BigDecimal.valueOf(amountFen, 2));
        return db;
    }

    @Test
    void legacyTotalsAndFractionsSurviveImport() throws Exception {
        var target = emptyDatabase();
        new PricingSchema(target);
        var old = oldDatabase(2000);
        LegacyFareImport.copy(old, target);
        assertEquals(2000L, target.queryForObject("SELECT amount_fen FROM pricing_bill", Long.class));
        assertEquals(1201L, target.queryForObject("SELECT duration_seconds FROM pricing_bill", Long.class));
        assertEquals("20.01", target.queryForObject(
            "SELECT duration_minutes FROM pricing_import_evidence WHERE doc_kind='BILL'", String.class));
        assertThrows(IllegalStateException.class, () -> LegacyFareImport.copy(old, target));
    }

    @Test
    void mismatchingLegacyTotalRollsBackEntireImport() throws Exception {
        var target = emptyDatabase();
        new PricingSchema(target);
        assertThrows(IllegalStateException.class, () -> LegacyFareImport.copy(oldDatabase(2010), target));
        assertEquals(0, target.queryForObject("SELECT COUNT(*) FROM pricing_city", Integer.class));
    }

    @Test
    void upgradeRetainsExistingRulesAndDetectsEditedHistory() throws Exception {
        var target = emptyDatabase();
        target.execute("CREATE TABLE pricing_schema_version(version_no INT PRIMARY KEY,checksum VARCHAR(32) NOT NULL)");
        PricingSchema.apply(target, 1, "V1__pricing.sql");
        target.update("INSERT INTO pricing_city VALUES ('XIAN','西安',TRUE)");
        new PricingSchema(target);
        new PricingSchema(target);
        assertEquals(5, target.queryForObject("SELECT COUNT(*) FROM pricing_schema_version", Integer.class));
        assertEquals(0, target.queryForObject("SELECT COUNT(*) FROM pricing_policy", Integer.class));
        assertEquals(0, target.queryForObject("SELECT COUNT(*) FROM pricing_city_stop_check", Integer.class));
        assertEquals("XIAN", target.queryForObject("SELECT code FROM pricing_city", String.class));
        target.update("UPDATE pricing_schema_version SET checksum='changed' WHERE version_no=1");
        assertThrows(IllegalStateException.class, () -> new PricingSchema(target));
    }
}
