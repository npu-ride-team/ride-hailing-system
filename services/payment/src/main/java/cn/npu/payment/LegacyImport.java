package cn.npu.payment;

import java.sql.Connection;
import java.util.Collections;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

/** Offline migration. Source must be a frozen backup and target must be an empty, private schema. */
final class LegacyImport {
    private LegacyImport() {}

    static void run() throws Exception {
        String sourceUrl = required("LEGACY_DB_URL"), targetUrl = required("DB_URL");
        if (sourceUrl.split("[;?]", 2)[0].equals(targetUrl.split("[;?]", 2)[0])) {
            throw new IllegalArgumentException("Choose a separate target schema");
        }
        var source =
            new DriverManagerDataSource(sourceUrl, required("LEGACY_DB_USER"), System.getenv("LEGACY_DB_PASSWORD"));
        var target = new DriverManagerDataSource(targetUrl, required("DB_USER"), System.getenv("DB_PASSWORD"));
        try (Connection connection = source.getConnection()) {
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setAutoCommit(false);
            var old = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            var next = new JdbcTemplate(target);
            // Preflight the source before creating the target schema.
            if (old.queryForObject("SELECT COUNT(*) FROM money_payments WHERE status NOT IN ('SUCCESS','FAILED')",
                Long.class) > 0) {
                throw new IllegalStateException("Resolve pending legacy payments before import");
            }
            new Migrations(target, next).migrate();
            var transaction = new TransactionTemplate(new DataSourceTransactionManager(target));
            transaction.executeWithoutResult(unused -> copy(old, next));
            connection.rollback();
        }
        System.out.println("Historical payment rows imported and wallet reconciliation verified.");
    }

    private static String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return value;
    }

    record Table(String source, String target, String projection, String columns) {
    }

    // SQL arithmetic operates on DECIMAL amounts; no binary floating point conversion.
    private static final List<Table> TABLES = List.of(
        new Table("money_wallets", "wallets", "owner_id,balance*100,default_channel",
            "owner_id,balance_fen,default_channel"),
        new Table("money_payments", "payments",
            "id,order_id,bill_id,passenger_id,driver_id,amount*100,channel,'LEGACY',status,request_key,created_at",
            "id,order_id,bill_id,passenger_id,driver_id,amount_fen,channel,outcome,status,request_key,created_at"),
        new Table("money_refunds", "refunds",
            "id,payment_id,order_id,amount*100,reason,actor_id,status,request_key,created_at,created_at",
            "id,payment_id,order_id,amount_fen,reason,actor_id,status,request_key,created_at,settled_at"),
        new Table("money_withdrawals", "withdrawals",
            "id,owner_id,amount*100,account_label,status,request_key,created_at,reviewer_id",
            "id,owner_id,amount_fen,account_label,status,request_key,created_at,reviewer_id"),
        new Table("money_topups", "topups", "id,owner_id,amount*100,actor_id,request_key",
            "id,owner_id,amount_fen,actor_id,request_key"),
        new Table("money_ledger", "entries", "id,owner_id,delta*100,kind,reference_id,created_at",
            "id,owner_id,delta_fen,kind,reference_id,created_at"));

    static void copy(JdbcTemplate old, JdbcTemplate next) {
        for (String table : List.of("wallets", "payments", "refunds", "withdrawals", "topups", "entries", "fund_events",
            "order_locks", "fund_holds", "fund_journal", "fund_audit", "payout_sagas", "channel_callbacks")) {
            if (next.queryForObject("SELECT COUNT(*) FROM " + table, Long.class) != 0L) {
                throw new IllegalStateException("Target has existing data: " + table);
            }
        }
        for (Table table : TABLES) {
            int fields = table.columns.split(",").length;
            String insert = "INSERT INTO " + table.target + "(" + table.columns + ") VALUES("
                + String.join(",", Collections.nCopies(fields, "?")) + ")";
            old.query("SELECT " + table.projection + " FROM " + table.source,
                (org.springframework.jdbc.core.RowCallbackHandler)rs -> {
                    Object[] values = new Object[fields];
                    for (int i = 0; i < fields; i++) {
                        values[i] = rs.getObject(i + 1);
                    }
                    next.update(insert, values);
                });
            long expected = old.queryForObject("SELECT COUNT(*) FROM " + table.source, Long.class);
            if (next.queryForObject("SELECT COUNT(*) FROM " + table.target, Long.class) != expected) {
                throw new IllegalStateException("Historical row count mismatch for " + table.source);
            }
        }
        next.update("INSERT INTO order_locks(order_id) SELECT DISTINCT order_id FROM payments");
        Ledger.backfill(next);
        var differences = new Wallets(new Store(next), false).differences();
        if (!differences.isEmpty()) {
            throw new IllegalStateException("Wallet reconciliation mismatch; import rolled back");
        }
    }
}
