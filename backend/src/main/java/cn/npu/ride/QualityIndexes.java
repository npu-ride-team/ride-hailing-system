package cn.npu.ride;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.sql.DataSource;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** 既有库和新库共用的增量索引。MySQL 8 不支持 CREATE INDEX IF NOT EXISTS。 */
@Component
@Order(5)
@ConditionalOnProperty(name = "ride.quality.indexes", havingValue = "true", matchIfMissing = true)
public class QualityIndexes implements ApplicationRunner {
    private final DataSource source;

    public QualityIndexes(DataSource source) {
        this.source = source;
    }

    private record Index(String table, String name, String columns) {
    }

    private static final List<Index> INDEXES = List.of(new Index("ride_orders", "ix_orders_day", "created_at,status"),
        new Index("ride_orders", "ix_orders_wait", "status,created_at"),
        new Index("ride_orders", "ix_orders_unpaid", "status,updated_at"),
        new Index("money_ledger", "ix_income_day", "owner_id,created_at,kind,delta"),
        new Index("money_ledger", "ix_turnover_day", "kind,created_at,delta"),
        new Index("money_ledger", "ix_ledger_owner_page", "owner_id,id"),
        new Index("money_withdrawals", "ix_withdraw_driver_page", "owner_id,created_at,id"),
        new Index("money_withdrawals", "ix_withdraw_review_page", "status,created_at,id"),
        new Index("money_withdrawals", "ix_withdraw_driver_state", "owner_id,status,created_at,id"),
        new Index("money_payments", "ix_payment_recheck", "status,created_at"),
        new Index("money_refunds", "ix_refund_recheck", "status,created_at"),
        new Index("ride_messages", "ix_inbox_unread", "recipient,read_at,id"),
        new Index("t_dispatch_task", "ix_offer_driver", "driver_id,status,active_flag,expires_at"),
        new Index("t_dispatch_task", "ix_offer_expiry", "status,active_flag,expires_at"),
        new Index("t_driver_location", "ix_trip_trace", "driver_id,order_id,seq"));

    @Override
    public void run(ApplicationArguments args) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            Set<String> checked = new HashSet<>();
            Set<String> names = new HashSet<>();
            for (Index index : INDEXES) {
                if (checked.add(index.table())) {
                    names.addAll(existing(connection, index.table()));
                }
                if (names.contains(index.name())) {
                    continue;
                }
                try {
                    statement.execute(
                        "CREATE INDEX " + index.name() + " ON " + index.table() + " (" + index.columns() + ")");
                } catch (SQLException e) {
                    // 并行启动时只接受另一个实例已建完同名索引的情况。
                    if (!existing(connection, index.table()).contains(index.name())) {
                        throw e;
                    }
                }
            }
        }
    }

    private Set<String> existing(Connection connection, String table) throws SQLException {
        var meta = connection.getMetaData();
        var names = new HashSet<String>();
        String identifier = meta.storesUpperCaseIdentifiers() ? table.toUpperCase(Locale.ROOT) : table;
        try (var rs = meta.getIndexInfo(connection.getCatalog(), connection.getSchema(), identifier, false, true)) {
            while (rs.next()) {
                var name = rs.getString("INDEX_NAME");
                if (name != null) {
                    names.add(name.toLowerCase(Locale.ROOT));
                }
            }
        }
        return names;
    }
}
