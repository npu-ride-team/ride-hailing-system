package cn.npu.ride;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import com.rh.map.domain.model.RouteRecord;
import com.rh.map.infra.persistence.RouteCacheRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 两个独立的应用上下文，只共享本次测试专用的内存数据库。 */
class RecoveryRestartTest {
    private ConfigurableApplicationContext start(String database) {
        return SpringApplication.run(RideApplication.class, "--server.address=127.0.0.1", "--server.port=0",
            "--spring.datasource.url=" + database, "--spring.data.redis.host=127.0.0.1", "--spring.data.redis.port=1",
            "--ride.finance.recovery-ms=3600000", "--spring.main.banner-mode=off");
    }

    @Test
    void restartsAfterPaymentBeforeOrderConfirmation() {
        String database =
            "jdbc:h2:mem:restart_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        long orderId;
        try (var before = start(database)) {
            var db = before.getBean(JdbcTemplate.class);
            var auth = before.getBean(AuthService.class);
            var pricing = before.getBean(PricingService.class);
            var orders = before.getBean(OrderService.class);
            var passenger = auth.register("drill_passenger", UUID.randomUUID().toString(), "PASSENGER");
            var driver = auth.register("drill_driver", UUID.randomUUID().toString(), "DRIVER");
            pricing.city("DRILL", "西安演练城", true);
            pricing.rule("DRILL", "STANDARD", BigDecimal.TEN, BigDecimal.valueOf(3), BigDecimal.TWO, BigDecimal.ZERO);
            String route = before.getBean(RouteCacheRepository.class)
                .upsertAndGetId(new RouteRecord("drill", "drill", 108.940174, 34.341568, 108.948874, 34.351068,
                    "DEFAULT", 5000, 600, "[]", "AMAP", Instant.now().plusSeconds(900)));
            String quote =
                pricing.quote(passenger.id(), "DRILL", "STANDARD", route, BigDecimal.valueOf(5), BigDecimal.TEN, null)
                    .get("id").toString();
            orderId = ((Number)orders.createQuoted(passenger, quote, "学校", "车站", quote).get("id")).longValue();
            db.update("UPDATE ride_orders SET status='FINISHED',driver_id=? WHERE id=?", driver.id(), orderId);
            pricing.settleAndRequest(driver, orderId, BigDecimal.valueOf(7), BigDecimal.TEN);
            before.getBean(FinanceService.class).pay(passenger, orderId, "drill", "WECHAT", "SUCCESS");
            // 模拟恢复时只缺订单侧确认，保留完整的原交易和分账流水。
            assertEquals(1,
                db.update("UPDATE ride_orders SET status='PAYMENT_REQUESTED' WHERE id=? AND status='PAID'", orderId));
        }
        try (var after = start(database)) {
            var db = after.getBean(JdbcTemplate.class);
            var recovery = after.getBean(FinanceRecovery.class);
            recovery.recover();
            recovery.recover();
            assertEquals("PAID", db.queryForObject("SELECT status FROM ride_orders WHERE id=?", String.class, orderId));
            assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM money_ledger WHERE kind='INCOME'", Integer.class));
            assertEquals(new BigDecimal("14.40"),
                db.queryForObject("SELECT SUM(driver_amount) FROM money_payment_splits", BigDecimal.class));
            assertEquals(1,
                db.queryForObject("SELECT COUNT(*) FROM ride_events WHERE order_id=? AND action='PAYMENT_CONFIRMED'",
                    Integer.class, orderId));
        }
    }
}
