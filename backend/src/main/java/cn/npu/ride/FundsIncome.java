package cn.npu.ride;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;

import org.springframework.jdbc.core.JdbcTemplate;

import com.rh.common.time.Times;

/** IF-16。以入账日为准，退款按实际扣回日汇总，冻结、解冻与教学充值不算运营收入。 */
public final class FundsIncome {
    private FundsIncome() {}

    public record Totals(BigDecimal income, BigDecimal refunds) {
        public BigDecimal net() {
            return income.subtract(refunds);
        }
    }

    public static Totals today(JdbcTemplate db, long driverId, Instant now) {
        var start = Times.startOfDay(now.atZone(Times.ZONE).toLocalDate());
        return db.queryForObject("""
            SELECT COALESCE(SUM(CASE WHEN kind='INCOME' THEN delta ELSE 0 END),0) income,
                   COALESCE(SUM(CASE WHEN kind='REFUND_DEBIT' THEN -delta ELSE 0 END),0) refunds
            FROM money_ledger WHERE owner_id=? AND created_at>=? AND created_at<=?
            """, (rs, row) -> new Totals(rs.getBigDecimal("income"), rs.getBigDecimal("refunds")), driverId,
            Timestamp.from(start), Timestamp.from(now));
    }
}
