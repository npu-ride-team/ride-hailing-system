package cn.npu.ride;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.function.Consumer;

/** 每次仅取一批，按上次补查时间轮转。独立事务避免一笔坏账阻塞其他订单。 */
@Component
public class FinanceRecovery {
    private static final Logger log = LoggerFactory.getLogger(FinanceRecovery.class);
    private final JdbcTemplate db;
    private final FinanceService money;

    public FinanceRecovery(JdbcTemplate db, FinanceService money) {
        this.db = db;
        this.money = money;
    }

    @Scheduled(initialDelayString="${ride.finance.recovery-ms:30000}", fixedDelayString="${ride.finance.recovery-ms:30000}")
    public void recover() {
        run(db.queryForList("""
                SELECT p.id FROM money_payments p
                LEFT JOIN money_payment_checks c ON c.payment_id=p.id
                WHERE p.status IN ('UNKNOWN','PENDING')
                ORDER BY COALESCE(c.last_checked,p.created_at),p.id LIMIT 50
                """, String.class), money::recheckPayment);
        run(db.queryForList("""
                SELECT p.id FROM money_payments p JOIN ride_orders o ON o.id=p.order_id
                WHERE p.status='SUCCESS' AND o.status='PAYMENT_REQUESTED'
                ORDER BY p.created_at,p.id LIMIT 50
                """, String.class), money::recheckPayment);
        run(db.queryForList("""
                SELECT r.id FROM money_refunds r
                LEFT JOIN money_refund_reviews c ON c.refund_id=r.id
                WHERE r.status='PENDING'
                ORDER BY COALESCE(c.last_checked,r.created_at),r.id LIMIT 50
                """, String.class), money::recheckRefund);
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
