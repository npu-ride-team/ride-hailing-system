package cn.npu.ride;

import com.rh.dispatch.domain.event.OutboxService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static cn.npu.ride.ApiError.require;

/** 与业务数据同事务写入通知。投递由现有 outbox 负责，客户端仍以重新查询的账单为准。 */
@Service
public class PaymentUpdates {
    private final JdbcTemplate db;
    private final OutboxService outbox;
    private final Inbox inbox;

    public PaymentUpdates(JdbcTemplate db, OutboxService outbox, Inbox inbox) {
        this.inbox = inbox;
        this.db = db;
        this.outbox = outbox;
    }

    void requested(long id) {
        publish(id, "PAY_REQUEST", "PAYMENT_REQUESTED", false);
    }

    void result(long id, String status) {
        publish(id, "PAY_RESULT", status, true);
    }

    @Transactional
    public void remind(AuthService.User driver, long id) {
        AuthService.role(driver, "DRIVER");
        var rows = db.queryForList("SELECT driver_id,status FROM ride_orders WHERE id=? FOR UPDATE", id);
        require(!rows.isEmpty(), 404, "订单不存在");
        var order = rows.get(0);
        require(order.get("driver_id") instanceof Number owner && owner.longValue() == driver.id(),
                403, "只能提醒本人承接的订单");
        require("PAYMENT_REQUESTED".equals(order.get("status")),409,"该订单无需提醒支付");
        require(db.queryForList("""
                SELECT id FROM money_payments WHERE order_id=? AND status IN ('UNKNOWN','PENDING','SUCCESS')
                """, id).isEmpty(),409,"支付结果待核对或已经成功，请勿催付");
        Timestamp last = db.queryForObject("""
                SELECT MAX(created_at) FROM ride_events WHERE order_id=? AND action='remind-payment'
                """, Timestamp.class, id);
        require(last == null || !last.toInstant().plusSeconds(60).isAfter(Instant.now()),
                429, "已提醒乘客，请在一分钟后再试");
        db.update("INSERT INTO ride_events(order_id,actor_id,action) VALUES (?,?,'remind-payment')", id, driver.id());
        inbox.send(db.queryForObject("SELECT passenger_id FROM ride_orders WHERE id=?",Long.class,id),
                "支付提醒","司机提醒您核对行程 #"+id+" 的账单并支付",id);
        publish(id, "PAY_REMINDER", "PAYMENT_REQUESTED", false);
    }

    private void publish(long id, String event, String status, boolean includeDriver) {
        var order = db.queryForMap("SELECT passenger_id,driver_id,version,amount FROM ride_orders WHERE id=?", id);
        var passenger = Map.of("userId",order.get("passenger_id").toString(), "role","PASSENGER");
        var driver = Map.of("userId",order.get("driver_id").toString(), "role","DRIVER");
        outbox.recordPush(event, Long.toString(id), ((Number) order.get("version")).longValue(),
                includeDriver ? List.of(passenger, driver) : List.of(passenger),
                Map.of("orderId",Long.toString(id), "status",status, "amount",order.get("amount")));
    }
}
