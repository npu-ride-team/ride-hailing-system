package cn.npu.payment;

import java.sql.Connection;
import java.util.List;

import javax.sql.DataSource;

import jakarta.annotation.PostConstruct;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class Migrations {
    private final DataSource source;
    private final JdbcTemplate db;

    Migrations(DataSource source, JdbcTemplate db) {
        this.source = source;
        this.db = db;
    }

    @PostConstruct
    void migrate() throws Exception {
        try (Connection lock = source.getConnection()) {
            if ("MySQL".equalsIgnoreCase(lock.getMetaData().getDatabaseProductName())) {
                String name = "ride-payment-migrate-" + Integer.toUnsignedString(lock.getCatalog().hashCode());
                try (var get = lock.prepareStatement("SELECT GET_LOCK(?,30)");
                    var release = lock.prepareStatement("SELECT RELEASE_LOCK(?)")) {
                    get.setString(1, name);
                    try (var result = get.executeQuery()) {
                        if (!result.next() || result.getInt(1) != 1) {
                            throw new IllegalStateException("Timed out waiting for payment migrations");
                        }
                    }
                    try {
                        applyVersions();
                    } finally {
                        release.setString(1, name);
                        release.execute();
                    }
                }
            } else {
                synchronized (Migrations.class) {
                    applyVersions();
                }
            }
        }
    }

    private void applyVersions() throws Exception {
        db.execute(
            "CREATE TABLE IF NOT EXISTS fund_schema_versions (version_id INT PRIMARY KEY, checksum VARCHAR(64) NOT NULL)");
        int version = 0;
        for (String script : List.of("V1__accounts.sql", "V2__outbox.sql", "V3__withdrawal_review.sql",
            "V4__daily_income_index.sql", "V5__event_lease.sql", "V6__ledger.sql", "V7__history_and_payouts.sql",
            "V8__callback.sql", "V9__wallet_history.sql")) {
            version++;
            var resource = new ClassPathResource("db/migration/" + script);
            String checksum;
            try (var stream = resource.getInputStream()) {
                checksum = java.util.HexFormat.of()
                    .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(stream.readAllBytes()));
            }
            var installed =
                db.queryForList("SELECT checksum FROM fund_schema_versions WHERE version_id=?", String.class, version);
            if (installed.isEmpty()) {
                try (Connection connection = source.getConnection()) {
                    // MySQL commits DDL before version bookkeeping. Resume interrupted DDL.
                    boolean applied = false;
                    if (version == 3) {
                        try (var columns = connection.getMetaData().getColumns(connection.getCatalog(), null,
                            "withdrawals", "reviewer_id")) {
                            applied = columns.next();
                        }
                    }
                    if (version == 4) {
                        try (var indexes = connection.getMetaData().getIndexInfo(connection.getCatalog(), null,
                            "entries", false, false)) {
                            while (indexes.next()) {
                                if ("ix_entry_owner_kind_date".equalsIgnoreCase(indexes.getString("INDEX_NAME"))) {
                                    applied = true;
                                }
                            }
                        }
                    }
                    if (version == 5) {
                        try (var columns = connection.getMetaData().getColumns(connection.getCatalog(), null,
                            "fund_events", "lease_token")) {
                            applied = columns.next();
                        }
                    }
                    if (version == 9) {
                        applyHistoryIndexes(connection, resource);
                    } else if (!applied) {
                        ScriptUtils.executeSqlScript(connection, resource);
                    }
                }
                int current = version;
                new TransactionTemplate(new DataSourceTransactionManager(source)).executeWithoutResult(tx -> {
                    if (current == 6) {
                        Ledger.backfill(db);
                    }
                    db.update("INSERT INTO fund_schema_versions(version_id,checksum) VALUES(?,?)", current, checksum);
                });
            }
            if (!checksum.equals(db.queryForObject("SELECT checksum FROM fund_schema_versions WHERE version_id=?",
                String.class, version))) {
                throw new IllegalStateException("Changed payment migration: " + script);
            }
        }
    }

    // Each V9 line is one CREATE INDEX. MySQL may have committed only part of this migration.
    private void applyHistoryIndexes(Connection connection, ClassPathResource resource) throws Exception {
        var ddl = java.util.regex.Pattern.compile("CREATE INDEX (\\w+) ON (\\w+)\\([\\w,]+\\);");
        try (var input = resource.getInputStream(); var statement = connection.createStatement()) {
            for (String line : new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).lines()
                .toList()) {
                var match = ddl.matcher(line);
                if (!match.matches()) {
                    throw new IllegalStateException("Invalid V9 index statement");
                }
                boolean exists = false;
                try (var indexes = connection.getMetaData().getIndexInfo(connection.getCatalog(), null, match.group(2),
                    false, false)) {
                    while (indexes.next()) {
                        if (match.group(1).equalsIgnoreCase(indexes.getString("INDEX_NAME"))) {
                            exists = true;
                        }
                    }
                }
                if (!exists) {
                    statement.execute(line);
                }
            }
        }
    }
}
