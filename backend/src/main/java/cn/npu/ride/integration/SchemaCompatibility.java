package cn.npu.ride.integration;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 兼容旧开发库的轻量结构升级。
 *
 * <p>
 * 仓库此前使用 {@code CREATE TABLE IF NOT EXISTS} 而没有 Flyway；已有的 H2 文件库不会因为 改了建表脚本就自动多出新列。这里只补齐缺失列，不删除、不改写业务数据。
 * </p>
 */
@Component
@Order(0)
public class SchemaCompatibility implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(SchemaCompatibility.class);

    private final DataSource dataSource;
    private final JdbcTemplate db;

    public SchemaCompatibility(DataSource dataSource, JdbcTemplate db) {
        this.dataSource = dataSource;
        this.db = db;
    }

    @Override
    public void run(ApplicationArguments args) {
        Set<String> columns = columnsOf("ride_orders");
        add("version", "ALTER TABLE ride_orders ADD COLUMN version INT NOT NULL DEFAULT 0", columns);
        add("origin_lng", "ALTER TABLE ride_orders ADD COLUMN origin_lng DECIMAL(10,6)", columns);
        add("origin_lat", "ALTER TABLE ride_orders ADD COLUMN origin_lat DECIMAL(10,6)", columns);
        add("dest_lng", "ALTER TABLE ride_orders ADD COLUMN dest_lng DECIMAL(10,6)", columns);
        add("dest_lat", "ALTER TABLE ride_orders ADD COLUMN dest_lat DECIMAL(10,6)", columns);
        // 旧申请保留空值，由审核接口识别。司机下一次提交时才会写入新的申请编号。
        if (!columnsOf("driver_applications").contains("application_id")) {
            db.execute("ALTER TABLE driver_applications ADD COLUMN application_id VARCHAR(36)");
        }
    }

    private void add(String column, String sql, Set<String> existing) {
        if (existing.contains(column)) {
            return;
        }
        try {
            db.execute(sql);
            LOG.info("已补齐旧库字段 ride_orders.{}", column);
        } catch (RuntimeException ex) {
            LOG.warn("补齐字段失败 ride_orders.{}：{}", column, ex.getMessage());
        }
    }

    private Set<String> columnsOf(String table) {
        Set<String> result = new HashSet<>();
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData metadata = connection.getMetaData();
            for (String candidate : new String[] {table, table.toUpperCase(Locale.ROOT),
                table.toLowerCase(Locale.ROOT)}) {
                try (ResultSet rs = metadata.getColumns(connection.getCatalog(), null, candidate, null)) {
                    while (rs.next()) {
                        result.add(rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
                    }
                }
                if (!result.isEmpty()) {
                    break;
                }
            }
        } catch (Exception ex) {
            LOG.warn("读取表结构失败 table={}：{}", table, ex.getMessage());
        }
        return result;
    }
}
