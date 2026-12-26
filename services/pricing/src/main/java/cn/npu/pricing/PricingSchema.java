package cn.npu.pricing;

import java.nio.charset.StandardCharsets;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;
import org.springframework.util.DigestUtils;

/** Versioned service-owned DDL. V1 statements are safe to resume after a MySQL DDL auto-commit. */
@Component
class PricingSchema {
    PricingSchema(JdbcTemplate db) throws Exception {
        db.execute(
            "CREATE TABLE IF NOT EXISTS pricing_schema_version (version_no INT PRIMARY KEY, checksum VARCHAR(32) NOT NULL)");
        apply(db, 1, "V1__pricing.sql");
        apply(db, 2, "V2__import_evidence.sql");
        apply(db, 3, "V3__used_quotes.sql");
        apply(db, 4, "V4__city_stop_check.sql");
        apply(db, 5, "V5__price_policy.sql");
    }

    static void apply(JdbcTemplate db, int version, String filename) throws Exception {
        var script = new ClassPathResource("db/migrations/" + filename);
        String checksum;
        try (var input = script.getInputStream()) {
            checksum = DigestUtils.md5DigestAsHex(input);
        }
        var versions =
            db.queryForList("SELECT checksum FROM pricing_schema_version WHERE version_no=?", String.class, version);
        if (versions.isEmpty()) {
            var migrator = new ResourceDatabasePopulator(script);
            migrator.setSqlScriptEncoding(StandardCharsets.UTF_8.name());
            migrator.execute(db.getDataSource());
            try {
                db.update("INSERT INTO pricing_schema_version(version_no,checksum) VALUES (?,?)", version, checksum);
            } catch (org.springframework.dao.DuplicateKeyException concurrentStartup) {
                versions = db.queryForList("SELECT checksum FROM pricing_schema_version WHERE version_no=?",
                    String.class, version);
            }
        }
        if (!versions.isEmpty() && !checksum.equals(versions.get(0))) {
            throw new IllegalStateException("Applied pricing migration V" + version + " checksum mismatch");
        }
    }
}
