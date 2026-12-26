package cn.npu.ride;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.function.Consumer;

/** 每次仅取一批，按上次补查时间轮转。独立事务避免一笔坏账阻塞其他订单。 */
@Component
public class FinanceRecovery {
    private static final Logger log = LoggerFactory.getLogger(FinanceRecovery.class);
    private final JdbcTemplate db;
    private final FinanceService money;
    private final Clock clock;

    public FinanceRecovery(JdbcTemplate db, FinanceService money, Clock clock) {
        this.db = db;
        this.money = money;
        this.clock = clock;
    }

    @Scheduled(initialDelayString="${ride.finance.recovery-ms:30000}", fixedDelayString="${ride.finance.recovery-ms:30000}")
    public void recover() {
        run(db.queryForList("""
                SELECT p.id FROM money_payments p
                LEFT JOIN money_payment_checks c ON c.payment_id=p.id
                WHERE p.status IN ('UNKNOWN','PENDING')
                ORDER BY COALESCE(c.last_checked,p.created_at),p.id LIMIT 50
                """, String.class), money::recheckPayment);
        recoverPaidOrders();
        run(db.queryForList("""
                SELECT r.id FROM money_refunds r
                LEFT JOIN money_refund_reviews c ON c.refund_id=r.id
                WHERE r.status='PENDING'
                ORDER BY COALESCE(c.last_checked,r.created_at),r.id LIMIT 50
                """, String.class), money::recheckRefund);
    }

    private record Sync(String id, long order, int attempts) {}

    private void recoverPaidOrders() {
        var now = clock.instant();
        var due = db.query("""
                SELECT p.id,p.order_id,COALESCE(r.attempts,0)
                FROM money_payments p JOIN ride_orders o ON o.id=p.order_id
                LEFT JOIN money_payment_sync_retries r ON r.payment_id=p.id
                WHERE p.status='SUCCESS' AND o.status='PAYMENT_REQUESTED'
                  AND (r.next_check IS NULL OR r.next_check<=?)
                ORDER BY COALESCE(r.next_check,p.created_at),p.id LIMIT 50
                """, (rs,n) -> new Sync(rs.getString(1),rs.getLong(2),rs.getInt(3)), Timestamp.from(now));
        for (var item : due) {
            // 独立提交重试时间。即使后面的核对事务回滚，也不会一直挤占首批名额。
            try {
                if (item.attempts() == 0) {
                    db.update("""
                            INSERT INTO money_payment_sync_retries(payment_id) VALUES (?)
                            ON DUPLICATE KEY UPDATE payment_id=payment_id
                            """, item.id());
                }
                long seconds = Math.min(900, 30L << Math.min(item.attempts(), 5));
                if (db.update("""
                        UPDATE money_payment_sync_retries SET attempts=attempts+1,next_check=?
                        WHERE payment_id=? AND attempts=? AND (next_check IS NULL OR next_check<=?)
                        """, Timestamp.from(now.plusSeconds(seconds)),item.id(),item.attempts(),Timestamp.from(now)) != 1)
                    continue;
                money.recheckPayment(item.id());
            } catch (RuntimeException e) {
                log.warn("支付同步补查失败，订单 {}，错误类型 {}", item.order(),e.getClass().getSimpleName());
                try {
                    money.alertPaymentSync(item.id(),item.order());
                } catch (RuntimeException alertError) {
                    log.warn("支付同步告警失败，订单 {}，错误类型 {}",item.order(),alertError.getClass().getSimpleName());
                }
            }
        }
    }

    private static void run(List<String> ids, Consumer<String> task) {
        for (var id : ids) {
            try {
                task.accept(id);
            } catch (RuntimeException e) {
                log.warn("资金补查失败，保留原状态供下次核对。记录 {}，错误类型 {}", id, e.getClass().getSimpleName());
            }
        }
    }
}
