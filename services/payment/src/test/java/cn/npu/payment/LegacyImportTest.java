package cn.npu.payment;

import java.nio.file.Path;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LegacyImportTest {
    @Test
    void copiesHistoricalRecordsAndRollsBackOnMismatch() throws Exception {
        var legacy = database();
        var target = database();
        var old = new JdbcTemplate(legacy);
        var next = new JdbcTemplate(target);
        new ResourceDatabasePopulator(new FileSystemResource(Path.of("../../backend/src/main/resources/schema.sql")))
            .execute(legacy);
        // Only this disposable legacy snapshot needs fixtures for all historical records.
        old.execute("SET REFERENTIAL_INTEGRITY FALSE");
        old.update("INSERT INTO money_wallets(owner_id,balance) VALUES(7,17.00)");
        old.update(
            "INSERT INTO money_payments(id,order_id,bill_id,passenger_id,driver_id,amount,channel,status,request_key) VALUES('payment',9,'bill',8,7,20,'ALIPAY','SUCCESS','first')");
        old.update(
            "INSERT INTO money_refunds(id,order_id,payment_id,amount,status,request_key,reason,actor_id) VALUES('refund',9,'payment',3,'SUCCESS','refund-key','fare',5)");
        old.update(
            "INSERT INTO money_ledger(owner_id,delta,kind,reference_id) VALUES(7,20,'INCOME','payment'),(7,-3,'REFUND_DEBIT','refund')");
        old.update(
            "INSERT INTO money_withdrawals(id,owner_id,amount,account_label,status,request_key,reviewer_id) VALUES('withdraw',7,1,'demo','REJECTED','wd',5)");
        old.update("INSERT INTO money_topups(id,owner_id,amount,request_key,actor_id) VALUES('top',8,1,'topkey',5)");
        new Migrations(target, next).migrate();
        var tx = new TransactionTemplate(new DataSourceTransactionManager(target));
        old.update("UPDATE money_wallets SET balance=16 WHERE owner_id=7");
        assertThrows(IllegalStateException.class,
            () -> tx.executeWithoutResult(ignored -> LegacyImport.copy(old, next)));
        assertEquals(0L, next.queryForObject("SELECT COUNT(*) FROM wallets", Long.class));
        old.update("UPDATE money_wallets SET balance=17 WHERE owner_id=7");
        tx.executeWithoutResult(ignored -> LegacyImport.copy(old, next));
        assertEquals(1700L, next.queryForObject("SELECT balance_fen FROM wallets", Long.class));
        assertEquals(300L, next.queryForObject("SELECT amount_fen FROM refunds", Long.class));
        assertEquals(5L, next.queryForObject("SELECT reviewer_id FROM withdrawals", Long.class));
        assertThrows(IllegalStateException.class,
            () -> tx.executeWithoutResult(ignored -> LegacyImport.copy(old, next)));
    }

    private DriverManagerDataSource database() {
        return new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
    }
}
