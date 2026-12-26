package cn.npu.ride;

import com.rh.common.time.Times;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.util.*;

import static cn.npu.ride.ApiError.require;

/** 运营报表只统计已成功的收款与退款。以司机流水的入账时刻划日，跨日退款不回写支付日。 */
@Service
public class FinanceRevenue {
    private final NamedParameterJdbcTemplate db;
    private final Clock clock;

    public FinanceRevenue(NamedParameterJdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    // 先分别获取支付和退款，避免一笔支付有多次退款时重复累计车费。
    private static final String EVENTS = """
            SELECT l.created_at,p.order_id,1 AS payment_count,p.amount AS paid,0 AS refunded,
                   COALESCE(s.platform_amount,0) AS platform,0 AS platform_refund,
                   l.delta AS driver_income,0 AS driver_refund
            FROM money_ledger l JOIN money_payments p ON p.id=l.reference_id AND p.driver_id=l.owner_id
            LEFT JOIN money_payment_splits s ON s.payment_id=p.id
            WHERE p.status='SUCCESS' AND l.kind='INCOME' %1$s
            UNION ALL
            SELECT l.created_at,r.order_id,0,0,r.amount,0,COALESCE(s.platform_amount,0),0,-l.delta
            FROM money_ledger l JOIN money_refunds r ON r.id=l.reference_id
            JOIN money_payments p ON p.id=r.payment_id AND p.driver_id=l.owner_id
            LEFT JOIN money_refund_splits s ON s.refund_id=r.id
            WHERE r.status='SUCCESS' AND l.kind='REFUND_DEBIT' %1$s
            """;
    private static final String SUMS = """
            SUM(e.payment_count) AS payments,COUNT(*)-SUM(e.payment_count) AS refunds,
            SUM(e.paid) AS paid,SUM(e.refunded) AS refunded,
            SUM(e.platform) AS platform,SUM(e.platform_refund) AS platform_refund,
            SUM(e.driver_income) AS driver_income,SUM(e.driver_refund) AS driver_refund
            """;

    record Amounts(long payments, long refunds, BigDecimal paid, BigDecimal refunded, BigDecimal platform,
                   BigDecimal platformRefund, BigDecimal driverIncome, BigDecimal driverRefund) {
        static final Amounts ZERO = new Amounts(0,0,BigDecimal.ZERO,BigDecimal.ZERO,
                BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO);

        static Amounts read(ResultSet rs) throws SQLException {
            return new Amounts(rs.getLong("payments"),rs.getLong("refunds"),
                    rs.getBigDecimal("paid"),rs.getBigDecimal("refunded"),
                    rs.getBigDecimal("platform"),rs.getBigDecimal("platform_refund"),
                    rs.getBigDecimal("driver_income"),rs.getBigDecimal("driver_refund"));
        }

        Amounts plus(Amounts other) {
            return new Amounts(payments + other.payments, refunds + other.refunds,
                    paid.add(other.paid), refunded.add(other.refunded),
                    platform.add(other.platform), platformRefund.add(other.platformRefund),
                    driverIncome.add(other.driverIncome), driverRefund.add(other.driverRefund));
        }

        Map<String,Object> summary() {
            var result = new LinkedHashMap<String,Object>();
            result.put("payment_count",payments);
            result.put("refund_count",refunds);
            result.put("paid",paid);
            result.put("refunded",refunded);
            result.put("platform_net",platform.subtract(platformRefund));
            result.put("driver_net",driverIncome.subtract(driverRefund));
            return result;
        }
    }

    Map<LocalDate,Amounts> days(Long driver, int days, LocalDate end) {
        require(days > 0 && days <= 31, 400, "每次可查询 1–31 天");
        LocalDate today = Times.today(clock);
        if (end == null) end = today;
        require(!end.isAfter(today) && end.getYear() >= 1001, 400, "请选择有效的截止日期");
        LocalDate start = end.minusDays(days - 1L);
        var rows = new LinkedHashMap<LocalDate,Amounts>();
        var params = new MapSqlParameterSource()
                .addValue("start",Timestamp.from(Times.startOfDay(start)))
                .addValue("stop",Timestamp.from(Times.endOfDayExclusive(end)));
        String filter = "AND l.created_at>=:start AND l.created_at<:stop";
        if (driver != null) {
            filter += " AND l.owner_id=:driver";
            params.addValue("driver",driver);
        }
        // 北京时间日界由应用计算，避免数据库与服务器使用不同的时区。
        var dayNo = new StringBuilder("CASE ");
        for (int i=0; i<days; i++) {
            LocalDate date = start.plusDays(i);
            rows.put(date,Amounts.ZERO);
            dayNo.append(" WHEN e.created_at<:d").append(i).append(" THEN ").append(i);
            params.addValue("d"+i,Timestamp.from(Times.endOfDayExclusive(date)));
        }
        String sql = "SELECT " + dayNo + " END AS day_no," + SUMS
                + " FROM (" + EVENTS.formatted(filter) + ") e GROUP BY day_no";
        db.query(sql, params, rs -> {
            rows.put(start.plusDays(rs.getInt("day_no")),Amounts.read(rs));
        });
        return rows;
    }

    // 下单和资金是两个独立事件流。按各自的发生时间分组，防止多次退款重复计单。
    List<Map<String,Object>> business(LocalDate start, LocalDate end) {
        var params = new MapSqlParameterSource()
                .addValue("start",Timestamp.from(Times.startOfDay(start)))
                .addValue("stop",Timestamp.from(Times.endOfDayExclusive(end)));
        var day = new StringBuilder("CASE ");
        int index=0;
        for (var date=start; !date.isAfter(end); date=date.plusDays(1)) {
            day.append(" WHEN x.created_at<:cut").append(index).append(" THEN ").append(index);
            params.addValue("cut"+index++,Timestamp.from(Times.endOfDayExclusive(date)));
        }
        day.append(" END");
        String sql = """
                SELECT %s AS day_index,o.city,COALESCE(r.vehicle_type,'UNKNOWN') AS tier,
                  SUM(x.orders_count) AS placed,SUM(x.cancelled) AS cancelled,SUM(x.completed) AS completed,
                  SUM(x.payment_count) AS payments,SUM(x.refund_count) AS refunds,
                  SUM(x.paid) AS gross,SUM(x.refunded) AS refunded,
                  SUM(x.platform_net) AS platform_net,SUM(x.driver_net) AS driver_net
                FROM (
                  SELECT id AS order_id,created_at,1 AS orders_count,
                    CASE WHEN status='CANCELLED' THEN 1 ELSE 0 END AS cancelled,
                    CASE WHEN status IN ('FINISHED','PAYMENT_REQUESTED','PAID') THEN 1 ELSE 0 END AS completed,
                    0 AS payment_count,0 AS refund_count,0 AS paid,0 AS refunded,0 AS platform_net,0 AS driver_net
                  FROM ride_orders WHERE created_at>=:start AND created_at<:stop
                  UNION ALL
                  SELECT e.order_id,e.created_at,0,0,0,e.payment_count,1-e.payment_count,e.paid,e.refunded,
                         e.platform-e.platform_refund,e.driver_income-e.driver_refund FROM (%s) e
                ) x JOIN ride_orders o ON o.id=x.order_id
                LEFT JOIN fare_order_quotes oq ON oq.order_id=o.id
                LEFT JOIN fare_quotes q ON q.id=oq.quote_id
                LEFT JOIN fare_rules r ON r.id=q.rule_id
                GROUP BY day_index,o.city,COALESCE(r.vehicle_type,'UNKNOWN')
                ORDER BY day_index,o.city,tier
                """.formatted(day, EVENTS.formatted("AND l.created_at>=:start AND l.created_at<:stop"));
        return db.queryForList(sql,params);
    }

    Map<String,Object> overview() {
        String sql = "SELECT o.city," + SUMS + " FROM (" + EVENTS.formatted("") + ") e"
                + " JOIN ride_orders o ON o.id=e.order_id GROUP BY o.city ORDER BY SUM(e.platform-e.platform_refund) DESC,o.city";
        var byCity = new LinkedHashMap<String,Amounts>();
        db.query(sql, rs -> {
            byCity.put(rs.getString("city"),Amounts.read(rs));
        });
        var cities = new ArrayList<Map<String,Object>>();
        var total = Amounts.ZERO;
        for (var entry : byCity.entrySet()) {
            var row = entry.getValue().summary();
            row.put("city",entry.getKey());
            cities.add(row);
            total = total.plus(entry.getValue());
        }
        var daily = new ArrayList<Map<String,Object>>();
        days(null,7,null).forEach((date,amounts) -> {
            var row = amounts.summary();
            row.put("date",date);
            daily.add(row);
        });
        var result = new LinkedHashMap<String,Object>();
        result.put("total",total.summary());
        result.put("cities",cities);
        result.put("daily",daily);
        result.put("today",daily.getLast());
        return result;
    }
}
