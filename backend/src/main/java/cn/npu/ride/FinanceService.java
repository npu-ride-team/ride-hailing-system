package cn.npu.ride;

import java.math.BigDecimal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

/** Local demonstrator: no real payment provider or bank transfer is invoked. */
@Service
public class FinanceService {
    private final JdbcTemplate db;private final OrderService orders;private final AuthService auth;
    private final PaymentUpdates updates;
    public FinanceService(JdbcTemplate db,OrderService orders,AuthService auth,PaymentUpdates updates){
        this.db=db;this.orders=orders;this.auth=auth;this.updates=updates;
    }
    static void amount(BigDecimal value){require(value!=null&&value.signum()>0&&value.scale()<=2&&value.compareTo(new BigDecimal("9999999.99"))<=0,400,"金额必须为正数，最多两位小数");}
    static String channel(String c){require(Set.of("BALANCE","WECHAT","ALIPAY").contains(c),400,"不支持的支付方式");return c;}
    private Map<String,Object> order(long id){var rows=db.queryForList("SELECT * FROM ride_orders WHERE id=? FOR UPDATE",id);require(!rows.isEmpty(),404,"订单不存在");return rows.get(0);}
    private void lockWallet(long owner){
        require(!db.queryForList("SELECT id FROM ride_users WHERE id=? FOR UPDATE",owner).isEmpty(),404,"用户不存在");
        if (db.queryForList("SELECT owner_id FROM money_wallets WHERE owner_id=? FOR UPDATE", owner).isEmpty())
            db.update("INSERT INTO money_wallets(owner_id,balance) VALUES (?,0)", owner);
    }
    private void move(long owner,BigDecimal delta,String kind,String reference){
        lockWallet(owner);
        require(db.update("UPDATE money_wallets SET balance=balance+? WHERE owner_id=? AND balance+?>=0",delta,owner,delta)==1,409,"钱包可用余额不足");
        db.update("INSERT INTO money_ledger(owner_id,delta,kind,reference_id) VALUES (?,?,?,?)",owner,delta,kind,reference);
    }
    @Transactional public Object wallet(AuthService.User u){lockWallet(u.id());return db.queryForMap("SELECT * FROM money_wallets WHERE owner_id=?",u.id());}
    public Object ledger(AuthService.User u) {
        // 司机收支明细仍有可核对的业务编号，用自己的流水号替代乘客的支付及退款凭证号。
        var rows = db.queryForList("""
                SELECT id,delta,kind,reference_id,created_at FROM money_ledger
                WHERE owner_id=? ORDER BY id DESC LIMIT 100
                """, u.id());
        if ("DRIVER".equals(u.role())) {
            for (var row : rows) {
                if (Set.of("INCOME", "REFUND_DEBIT").contains(row.get("kind")))
                    row.put("reference_id", "流水 #" + row.get("id"));
            }
        }
        return rows;
    }
    public Object summary(AuthService.User u){
        return db.queryForMap("SELECT COALESCE(SUM(CASE WHEN kind='INCOME' THEN delta ELSE 0 END),0) AS income, COALESCE(SUM(CASE WHEN kind='REFUND_DEBIT' THEN -delta ELSE 0 END),0) AS refunded, COALESCE(SUM(delta),0) AS ledger_balance FROM money_ledger WHERE owner_id=?",u.id());
    }
    @Transactional public Object preference(AuthService.User u,String c){
        role(u,"PASSENGER");lockWallet(u.id());channel(c);db.update("UPDATE money_wallets SET default_channel=? WHERE owner_id=?",c,u.id());return wallet(u);
    }
    private void reauth(AuthService.User u,String password){auth.verifyPassword(u.id(),password);}
    @Transactional public Object topup(AuthService.User admin,long owner,BigDecimal value,String key,String password){
        role(admin,"ADMIN");reauth(admin,password);amount(value);lockWallet(owner);
        var old=db.queryForList("SELECT * FROM money_topups WHERE owner_id=? AND request_key=? FOR UPDATE",owner,key);
        if(!old.isEmpty()){require(((BigDecimal)old.get(0).get("amount")).compareTo(value)==0,409,"同一请求键金额不一致");return old.get(0);}
        String id=UUID.randomUUID().toString();db.update("INSERT INTO money_topups(id,owner_id,amount,request_key,actor_id) VALUES (?,?,?,?,?)",id,owner,value,key,admin.id());move(owner,value,"DEMO_TOPUP",id);return db.queryForMap("SELECT * FROM money_topups WHERE id=?",id);
    }
    /** 付款页只展示最终账单。报价或未结算订单不作为付款凭证。 */
    public record Checkout(long orderId, String orderStatus, String billId, BigDecimal amount,
                           BigDecimal distanceKm, BigDecimal durationMinutes, String paymentId,
                           String channel, String status, BigDecimal refunded, BigDecimal refundable,
                           boolean canPay) {}

    @Transactional(readOnly = true)
    public Checkout checkout(AuthService.User user, long orderId) {
        var order = orders.detail(user, orderId);
        var bills = db.queryForList("SELECT * FROM fare_bills WHERE order_id=?", orderId);
        require(!bills.isEmpty(), 409, "行程尚未结算，请等待最终账单");
        var bill = bills.get(0);
        var value = verifiedAmount(order, bill);
        // 成功或仍待核对的支付优先于失败的历史尝试。
        var payments = db.queryForList("""
                SELECT id,channel,status FROM money_payments WHERE order_id=?
                ORDER BY CASE status WHEN 'SUCCESS' THEN 0 WHEN 'UNKNOWN' THEN 1
                                     WHEN 'PENDING' THEN 2 ELSE 3 END, created_at DESC, id DESC LIMIT 1
                """, orderId);
        Map<String,Object> payment = payments.isEmpty() ? Map.of() : payments.get(0);
        var status = (String) payment.getOrDefault("status", "UNPAID");
        var refunded = db.queryForObject("""
                SELECT COALESCE(SUM(amount),0) FROM money_refunds WHERE order_id=? AND status='SUCCESS'
                """, BigDecimal.class, orderId);
        var orderStatus = (String) order.get("status");
        boolean canPay = "PASSENGER".equals(user.role()) && "PAYMENT_REQUESTED".equals(orderStatus)
                && ("UNPAID".equals(status) || "FAILED".equals(status));
        boolean driver = "DRIVER".equals(user.role());
        return new Checkout(orderId, orderStatus, (String) bill.get("id"), value,
                (BigDecimal) bill.get("distance_km"), (BigDecimal) bill.get("duration_minutes"),
                driver ? null : (String) payment.get("id"), driver ? null : (String) payment.get("channel"),
                status, refunded,
                "SUCCESS".equals(status) ? value.subtract(refunded) : BigDecimal.ZERO, canPay);
    }

    private BigDecimal verifiedAmount(Map<String,Object> order, Map<String,Object> bill) {
        BigDecimal value = (BigDecimal) bill.get("amount");
        require(order.get("driver_id") != null && value.signum() > 0
                && value.compareTo((BigDecimal) order.get("amount")) == 0, 409, "订单与账单不符，请联系管理员核对");
        return value;
    }

    @Transactional public Object pay(AuthService.User u,long orderId,String key,String c,String outcome){
        role(u,"PASSENGER");channel(c);require(Set.of("SUCCESS","FAILURE","UNKNOWN").contains(outcome),400,"不支持的模拟结果");var o=order(orderId);
        require(((Number)o.get("passenger_id")).longValue()==u.id(),403,"只能支付自己的订单");
        var previous=db.queryForList("SELECT * FROM money_payments WHERE order_id=? AND request_key=?",orderId,key);
        if (!previous.isEmpty()) {
            var recorded = previous.get(0);
            require(recorded.get("channel").equals(c), 409, "重复请求方式不一致");
            // 重放同一笔成功支付时仅补确认订单，不重复改动钱包。
            if ("SUCCESS".equals(recorded.get("status")) && !"PAID".equals(o.get("status")))
                orders.confirmPayment(orderId);
            return recorded;
        }
        require(o.get("status").equals("PAYMENT_REQUESTED"),409,"订单不是待支付状态");
        require(db.queryForObject("SELECT COUNT(*) FROM money_payments WHERE order_id=? AND status IN ('SUCCESS','PENDING','UNKNOWN')",Integer.class,orderId)==0,409,"已有成功或待补查支付，请先查询");
        var bills=db.queryForList("SELECT * FROM fare_bills WHERE order_id=?",orderId);require(!bills.isEmpty(),409,"请先完成实际账单结算");var bill=bills.get(0);
        String id=UUID.randomUUID().toString();
        db.update("INSERT INTO money_payments(id,order_id,bill_id,passenger_id,driver_id,amount,channel,status,request_key) VALUES (?,?,?,?,?,?,?,'PENDING',?)",id,orderId,bill.get("id"),u.id(),o.get("driver_id"),verifiedAmount(o, bill),c,key);
        if (outcome.equals("SUCCESS")) complete(id);
        else {
            String state = outcome.equals("FAILURE") ? "FAILED" : "UNKNOWN";
            db.update("UPDATE money_payments SET status=? WHERE id=?", state, id);
            updates.result(orderId, state);
        }
        return db.queryForMap("SELECT * FROM money_payments WHERE id=?",id);
    }
    private void complete(String id){
        var p=db.queryForMap("SELECT * FROM money_payments WHERE id=? FOR UPDATE",id);
        if(p.get("status").equals("SUCCESS")){
            orders.confirmPayment(((Number)p.get("order_id")).longValue());
            return;
        }
        require(Set.of("PENDING","UNKNOWN").contains(p.get("status")),409,"该支付不能确认成功");
        long passenger=((Number)p.get("passenger_id")).longValue(),driver=((Number)p.get("driver_id")).longValue();
        // Stable wallet lock order for concurrent journeys involving the same accounts.
        lockWallet(Math.min(passenger,driver));lockWallet(Math.max(passenger,driver));
        BigDecimal value=(BigDecimal)p.get("amount");
        if(p.get("channel").equals("BALANCE"))move(passenger,value.negate(),"PAYMENT",id);
        move(driver,value,"INCOME",id);db.update("UPDATE money_payments SET status='SUCCESS' WHERE id=?",id);
        orders.confirmPayment(((Number)p.get("order_id")).longValue());
    }

    @Transactional public Object resolve(AuthService.User u,String id,boolean success,String password){
        role(u,"ADMIN");reauth(u,password);var rows=db.queryForList("SELECT order_id FROM money_payments WHERE id=?",id);require(!rows.isEmpty(),404,"支付不存在");order(((Number)rows.get(0).get("order_id")).longValue());
        var p=db.queryForMap("SELECT * FROM money_payments WHERE id=? FOR UPDATE",id);
        require(p.get("status").equals("UNKNOWN")||p.get("status").equals(success?"SUCCESS":"FAILED"),409,"支付不处于未知状态");
        if (success) complete(id);
        else if ("UNKNOWN".equals(p.get("status"))) {
            db.update("UPDATE money_payments SET status='FAILED' WHERE id=?",id);
            updates.result(((Number)p.get("order_id")).longValue(), "FAILED");
        }
        return db.queryForMap("SELECT * FROM money_payments WHERE id=?",id);
    }
    public Object payments(AuthService.User u, long id) {
        orders.detail(u, id);
        if ("DRIVER".equals(u.role()))
            return db.queryForList("""
                    SELECT order_id,bill_id,amount,status,created_at FROM money_payments
                    WHERE order_id=? ORDER BY created_at
                    """, id);
        return db.queryForList("SELECT * FROM money_payments WHERE order_id=? ORDER BY created_at", id);
    }
    public Map<String, String> payoutAccount(AuthService.User user) {
        role(user, "DRIVER");
        var labels = db.queryForList("SELECT account_label FROM money_payout_accounts WHERE owner_id=?",
                String.class, user.id());
        return Map.of("accountLabel", labels.isEmpty() ? "" : labels.get(0));
    }

    @Transactional
    public Map<String, String> bindPayoutAccount(AuthService.User user, String account, String password) {
        role(user, "DRIVER");
        reauth(user, password);
        require(account != null && !account.isBlank() && account.length() <= 80
                && account.codePoints().noneMatch(Character::isISOControl), 400, "请输入有效的模拟收款账户");
        lockWallet(user.id());
        String label = account.strip();
        db.update("""
                INSERT INTO money_payout_accounts(owner_id, account_label) VALUES(?,?)
                ON DUPLICATE KEY UPDATE account_label=?
                """, user.id(), label, label);
        return Map.of("accountLabel", label);
    }

    @Transactional public Object withdraw(AuthService.User u,BigDecimal value,String account,String key,String password){
        role(u,"DRIVER");reauth(u,password);amount(value);lockWallet(u.id());
        var previous=db.queryForList("SELECT * FROM money_withdrawals WHERE owner_id=? AND request_key=? FOR UPDATE",u.id(),key);
        if(!previous.isEmpty()){var old=previous.get(0);require(((BigDecimal)old.get("amount")).compareTo(value)==0&&old.get("account_label").equals(account),409,"提现重复请求参数不一致");return old;}
        // 旧申请重试返回当时的收款账户快照。新申请始终校验当前绑定关系。
        var labels = db.queryForList("SELECT account_label FROM money_payout_accounts WHERE owner_id=? FOR UPDATE",
                String.class, u.id());
        require(!labels.isEmpty(), 409, "请先绑定模拟收款账户");
        require(labels.get(0).equals(account), 409, "收款账户已变化，请刷新后确认");
        String id=UUID.randomUUID().toString();move(u.id(),value.negate(),"WITHDRAW_HOLD",id);
        db.update("INSERT INTO money_withdrawals(id,owner_id,amount,account_label,status,request_key) VALUES (?,?,?,?,'PENDING',?)",id,u.id(),value,account,key);return db.queryForMap("SELECT * FROM money_withdrawals WHERE id=?",id);
    }
    @Transactional public Object reviewWithdrawal(AuthService.User u,String id,boolean approve,String password){
        role(u,"ADMIN");reauth(u,password);var rows=db.queryForList("SELECT * FROM money_withdrawals WHERE id=? FOR UPDATE",id);require(!rows.isEmpty(),404,"提现不存在");var w=rows.get(0);String status=approve?"PAID":"REJECTED";
        if(w.get("status").equals(status))return w;require(w.get("status").equals("PENDING"),409,"提现已处理");
        if(!approve)move(((Number)w.get("owner_id")).longValue(),(BigDecimal)w.get("amount"),"WITHDRAW_RELEASE",id);
        db.update("UPDATE money_withdrawals SET status=?,reviewer_id=? WHERE id=?",status,u.id(),id);return db.queryForMap("SELECT * FROM money_withdrawals WHERE id=?",id);
    }
    public Object withdrawals(AuthService.User u){return u.role().equals("ADMIN")?db.queryForList("SELECT * FROM money_withdrawals ORDER BY created_at DESC LIMIT 100"):db.queryForList("SELECT * FROM money_withdrawals WHERE owner_id=? ORDER BY created_at DESC LIMIT 100",u.id());}
    @Transactional public Object refund(AuthService.User u,long orderId,BigDecimal value,String key,String reason,String password){
        role(u,"ADMIN");reauth(u,password);amount(value);
        var paidOrder = order(orderId);
        var previous=db.queryForList("SELECT * FROM money_refunds WHERE order_id=? AND request_key=? FOR UPDATE",orderId,key);
        if(!previous.isEmpty()){var r=previous.get(0);require(((BigDecimal)r.get("amount")).compareTo(value)==0&&r.get("reason").equals(reason),409,"退款重复请求参数不一致");return r;}
        var rows=db.queryForList("SELECT * FROM money_payments WHERE order_id=? AND status='SUCCESS' FOR UPDATE",orderId);require(!rows.isEmpty(),409,"订单没有成功支付");var p=rows.get(0);
        require("PAID".equals(paidOrder.get("status")),409,"订单尚未确认支付");
        // 二次验密可能已建立旧的一致性视图。持有订单锁后用当前读核算余额，避免两笔并发退款各自通过。
        BigDecimal returned = db.queryForList("""
                SELECT amount FROM money_refunds WHERE order_id=? AND status IN ('SUCCESS','PENDING') FOR UPDATE
                """, BigDecimal.class, orderId).stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        require(returned.add(value).compareTo((BigDecimal)p.get("amount"))<=0,409,"退款超过剩余可退金额");
        long passenger=((Number)p.get("passenger_id")).longValue(),driver=((Number)p.get("driver_id")).longValue();lockWallet(Math.min(passenger,driver));lockWallet(Math.max(passenger,driver));String id=UUID.randomUUID().toString();
        move(driver,value.negate(),"REFUND_DEBIT",id);
        if(p.get("channel").equals("BALANCE"))move(passenger,value,"REFUND_CREDIT",id);
        db.update("INSERT INTO money_refunds(id,order_id,payment_id,amount,status,request_key,reason,actor_id) VALUES (?,?,?,?,'SUCCESS',?,?,?)",id,orderId,p.get("id"),value,key,reason,u.id());
        orders.recordRefund(orderId,id);return db.queryForMap("SELECT * FROM money_refunds WHERE id=?",id);
    }
    public Object refunds(AuthService.User u, long id) {
        orders.detail(u, id);
        if ("DRIVER".equals(u.role()))
            return db.queryForList("""
                    SELECT order_id,amount,status,created_at FROM money_refunds
                    WHERE order_id=? ORDER BY created_at
                    """, id);
        return db.queryForList("SELECT * FROM money_refunds WHERE order_id=? ORDER BY created_at", id);
    }
}
