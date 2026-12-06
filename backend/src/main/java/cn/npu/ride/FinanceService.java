package cn.npu.ride;

import java.math.BigDecimal;
import java.util.*;
import com.rh.dispatch.domain.port.NotifyPort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

/** Local demonstrator: no real payment provider or bank transfer is invoked. */
@Service
public class FinanceService {
    private final JdbcTemplate db;private final OrderService orders;private final AuthService auth;
    private final ObjectProvider<NotifyPort> notifyPort;
    public FinanceService(JdbcTemplate db,OrderService orders,AuthService auth,ObjectProvider<NotifyPort> notifyPort){
        this.db=db;this.orders=orders;this.auth=auth;this.notifyPort=notifyPort;
    }
    static void amount(BigDecimal value){require(value!=null&&value.signum()>0&&value.scale()<=2&&value.compareTo(new BigDecimal("9999999.99"))<=0,400,"金额必须为正数，最多两位小数");}
    static String channel(String c){require(Set.of("BALANCE","WECHAT","ALIPAY").contains(c),400,"不支持的支付方式");return c;}
    private Map<String,Object> order(long id){var rows=db.queryForList("SELECT * FROM ride_orders WHERE id=? FOR UPDATE",id);require(!rows.isEmpty(),404,"订单不存在");return rows.get(0);}
    private void lockWallet(long owner){
        require(!db.queryForList("SELECT id FROM ride_users WHERE id=? FOR UPDATE",owner).isEmpty(),404,"用户不存在");
        if(db.queryForObject("SELECT COUNT(*) FROM money_wallets WHERE owner_id=?",Integer.class,owner)==0)db.update("INSERT INTO money_wallets(owner_id,balance) VALUES (?,0)",owner);
        db.queryForMap("SELECT owner_id FROM money_wallets WHERE owner_id=? FOR UPDATE",owner);
    }
    private void move(long owner,BigDecimal delta,String kind,String reference){
        lockWallet(owner);
        require(db.update("UPDATE money_wallets SET balance=balance+? WHERE owner_id=? AND balance+?>=0",delta,owner,delta)==1,409,"钱包可用余额不足");
        db.update("INSERT INTO money_ledger(owner_id,delta,kind,reference_id) VALUES (?,?,?,?)",owner,delta,kind,reference);
    }
    @Transactional public Object wallet(AuthService.User u){lockWallet(u.id());return db.queryForMap("SELECT * FROM money_wallets WHERE owner_id=?",u.id());}
    public Object ledger(AuthService.User u){return db.queryForList("SELECT id,delta,kind,reference_id,created_at FROM money_ledger WHERE owner_id=? ORDER BY id DESC LIMIT 100",u.id());}
    public Object summary(AuthService.User u){
        return db.queryForMap("SELECT COALESCE(SUM(CASE WHEN kind='INCOME' THEN delta ELSE 0 END),0) AS income, COALESCE(SUM(CASE WHEN kind='REFUND_DEBIT' THEN -delta ELSE 0 END),0) AS refunded, COALESCE(SUM(delta),0) AS ledger_balance FROM money_ledger WHERE owner_id=?",u.id());
    }
    @Transactional public Object preference(AuthService.User u,String c){
        role(u,"PASSENGER");lockWallet(u.id());channel(c);db.update("UPDATE money_wallets SET default_channel=? WHERE owner_id=?",c,u.id());return wallet(u);
    }
    private void reauth(AuthService.User u,String password){auth.verifyPassword(u.id(),password);}
    @Transactional public Object topup(AuthService.User admin,long owner,BigDecimal value,String key,String password){
        role(admin,"ADMIN");reauth(admin,password);amount(value);lockWallet(owner);
        var old=db.queryForList("SELECT * FROM money_topups WHERE owner_id=? AND request_key=?",owner,key);
        if(!old.isEmpty()){require(((BigDecimal)old.get(0).get("amount")).compareTo(value)==0,409,"同一请求键金额不一致");return old.get(0);}
        String id=UUID.randomUUID().toString();db.update("INSERT INTO money_topups(id,owner_id,amount,request_key,actor_id) VALUES (?,?,?,?,?)",id,owner,value,key,admin.id());move(owner,value,"DEMO_TOPUP",id);return db.queryForMap("SELECT * FROM money_topups WHERE id=?",id);
    }
    @Transactional public Object pay(AuthService.User u,long orderId,String key,String c,String outcome){
        role(u,"PASSENGER");channel(c);require(Set.of("SUCCESS","FAILURE","UNKNOWN").contains(outcome),400,"不支持的模拟结果");var o=order(orderId);
        require(((Number)o.get("passenger_id")).longValue()==u.id(),403,"只能支付自己的订单");
        var previous=db.queryForList("SELECT * FROM money_payments WHERE order_id=? AND request_key=?",orderId,key);
        if(!previous.isEmpty()){require(previous.get(0).get("channel").equals(c),409,"重复请求方式不一致");return previous.get(0);}
        require(o.get("status").equals("PAYMENT_REQUESTED"),409,"订单不是待支付状态");
        require(db.queryForObject("SELECT COUNT(*) FROM money_payments WHERE order_id=? AND status IN ('SUCCESS','UNKNOWN')",Integer.class,orderId)==0,409,"已有成功或待补查支付，请先查询");
        var bills=db.queryForList("SELECT * FROM fare_bills WHERE order_id=?",orderId);require(!bills.isEmpty(),409,"请先完成实际账单结算");var bill=bills.get(0);
        String id=UUID.randomUUID().toString();
        db.update("INSERT INTO money_payments(id,order_id,bill_id,passenger_id,driver_id,amount,channel,status,request_key) VALUES (?,?,?,?,?,?,?,'PENDING',?)",id,orderId,bill.get("id"),u.id(),o.get("driver_id"),bill.get("amount"),c,key);
        if(outcome.equals("SUCCESS")) complete(id);else db.update("UPDATE money_payments SET status=? WHERE id=?",outcome.equals("FAILURE")?"FAILED":"UNKNOWN",id);
        return db.queryForMap("SELECT * FROM money_payments WHERE id=?",id);
    }
    private void complete(String id){
        var p=db.queryForMap("SELECT * FROM money_payments WHERE id=? FOR UPDATE",id);
        if(p.get("status").equals("SUCCESS")){
            orders.confirmPayment(((Number)p.get("order_id")).longValue());
            notifyPaid(p);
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
        notifyPaid(p);
    }

    /**
     * 支付成功后推一条幂等的 PAY_RESULT 给司机与乘客，供后台订单角标感知支付结果。
     * 推送失败绝不阻塞支付主流程；司机此时可能已在跑新单，因此这里只推送，不做任何运力状态释放。
     */
    private void notifyPaid(Map<String,Object> payment){
        try{
            NotifyPort port=notifyPort.getIfAvailable();
            if(port==null)return;
            long orderId=((Number)payment.get("order_id")).longValue();
            List<NotifyPort.Target> targets=new ArrayList<>();
            if(payment.get("driver_id")!=null)targets.add(new NotifyPort.Target(String.valueOf(payment.get("driver_id")),"DRIVER"));
            if(payment.get("passenger_id")!=null)targets.add(new NotifyPort.Target(String.valueOf(payment.get("passenger_id")),"PASSENGER"));
            if(targets.isEmpty())return;
            Map<String,Object> payload=new LinkedHashMap<>();
            payload.put("orderId",Long.toString(orderId));
            payload.put("status","PAID");
            payload.put("amount",payment.get("amount"));
            port.push(new NotifyPort.Command(
                    "PAY_RESULT:"+orderId+":"+payment.get("id"),"PAY_RESULT",Long.toString(orderId),
                    orderId,targets,payload));
        }catch(Exception ex){
            // 推送失败不影响资金与订单事实
        }
    }
    @Transactional public Object resolve(AuthService.User u,String id,boolean success,String password){
        role(u,"ADMIN");reauth(u,password);var rows=db.queryForList("SELECT order_id FROM money_payments WHERE id=?",id);require(!rows.isEmpty(),404,"支付不存在");order(((Number)rows.get(0).get("order_id")).longValue());
        var p=db.queryForMap("SELECT * FROM money_payments WHERE id=? FOR UPDATE",id);
        require(p.get("status").equals("UNKNOWN")||p.get("status").equals(success?"SUCCESS":"FAILED"),409,"支付不处于未知状态");
        if(success)complete(id);else db.update("UPDATE money_payments SET status='FAILED' WHERE id=?",id);return db.queryForMap("SELECT * FROM money_payments WHERE id=?",id);
    }
    public Object payments(AuthService.User u,long id){orders.detail(u,id);return db.queryForList("SELECT * FROM money_payments WHERE order_id=? ORDER BY created_at",id);}
    @Transactional public Object withdraw(AuthService.User u,BigDecimal value,String account,String key,String password){
        role(u,"DRIVER");reauth(u,password);amount(value);lockWallet(u.id());
        var previous=db.queryForList("SELECT * FROM money_withdrawals WHERE owner_id=? AND request_key=?",u.id(),key);
        if(!previous.isEmpty()){var old=previous.get(0);require(((BigDecimal)old.get("amount")).compareTo(value)==0&&old.get("account_label").equals(account),409,"提现重复请求参数不一致");return old;}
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
        role(u,"ADMIN");reauth(u,password);amount(value);order(orderId);
        var previous=db.queryForList("SELECT * FROM money_refunds WHERE order_id=? AND request_key=?",orderId,key);
        if(!previous.isEmpty()){var r=previous.get(0);require(((BigDecimal)r.get("amount")).compareTo(value)==0&&r.get("reason").equals(reason),409,"退款重复请求参数不一致");return r;}
        var rows=db.queryForList("SELECT * FROM money_payments WHERE order_id=? AND status='SUCCESS' FOR UPDATE",orderId);require(!rows.isEmpty(),409,"订单没有成功支付");var p=rows.get(0);
        BigDecimal returned=db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM money_refunds WHERE order_id=?",BigDecimal.class,orderId);
        require(returned.add(value).compareTo((BigDecimal)p.get("amount"))<=0,409,"退款超过剩余可退金额");
        long passenger=((Number)p.get("passenger_id")).longValue(),driver=((Number)p.get("driver_id")).longValue();lockWallet(Math.min(passenger,driver));lockWallet(Math.max(passenger,driver));String id=UUID.randomUUID().toString();
        move(driver,value.negate(),"REFUND_DEBIT",id);
        if(p.get("channel").equals("BALANCE"))move(passenger,value,"REFUND_CREDIT",id);
        db.update("INSERT INTO money_refunds(id,order_id,payment_id,amount,status,request_key,reason,actor_id) VALUES (?,?,?,?,'SUCCESS',?,?,?)",id,orderId,p.get("id"),value,key,reason,u.id());
        orders.recordRefund(orderId,id);return db.queryForMap("SELECT * FROM money_refunds WHERE id=?",id);
    }
    public Object refunds(AuthService.User u,long id){orders.detail(u,id);return db.queryForList("SELECT * FROM money_refunds WHERE order_id=? ORDER BY created_at",id);}
}
