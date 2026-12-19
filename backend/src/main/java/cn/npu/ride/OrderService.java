package cn.npu.ride;

import java.math.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;
import cn.npu.ride.AuthService.User;

@Service
public class OrderService {
    private final JdbcTemplate db;
    public OrderService(JdbcTemplate db) { this.db = db; }
    @Transactional
    public Map<String,Object> createQuoted(User user,String quoteId,String origin,String destination) {
        role(user,"PASSENGER");
        var qs=db.queryForList("SELECT q.*,c.code,c.name,c.enabled FROM fare_quotes q JOIN fare_rules r ON q.rule_id=r.id JOIN fare_cities c ON r.city_code=c.code WHERE q.id=?",quoteId);
        require(!qs.isEmpty(),404,"报价不存在");var q=qs.get(0);
        require(((Number)q.get("owner_id")).longValue()==user.id(),403,"报价不属于当前乘客");
        // Same city lock as pricing administration closes the disable/create race.
        require(Boolean.TRUE.equals(db.queryForObject("SELECT enabled FROM fare_cities WHERE code=? FOR UPDATE",Boolean.class,q.get("code"))),409,"城市已停用");
        db.queryForMap("SELECT id FROM fare_quotes WHERE id=? FOR UPDATE",quoteId);
        var prior=db.queryForList("SELECT order_id FROM fare_order_quotes WHERE quote_id=?",quoteId);
        if(!prior.isEmpty()) {
            var old=raw(((Number)prior.get(0).get("order_id")).longValue());
            require(old.get("origin_name").equals(origin)&&old.get("destination_name").equals(destination),409,"重复建单参数不一致");return old;
        }
        require(((java.sql.Timestamp)q.get("expires_at")).toInstant().isAfter(java.time.Instant.now()),409,"报价已过期，请重新报价");
        var order=create(user,q.get("name").toString(),origin,destination,(BigDecimal)q.get("distance_km"));long id=((Number)order.get("id")).longValue();
        db.update("INSERT INTO fare_order_quotes(order_id,quote_id) VALUES (?,?)",id,quoteId);
        db.update("UPDATE ride_orders SET amount=? WHERE id=?",q.get("amount"),id);return raw(id);
    }
    @Transactional
    public void applyBill(long id) {
        var rows=db.queryForList("SELECT amount FROM fare_bills WHERE order_id=?",id);
        require(!rows.isEmpty(),409,"请先生成最终账单");
        require(db.update("UPDATE ride_orders SET amount=? WHERE id=? AND status IN ('FINISHED','PAYMENT_REQUESTED')",rows.get(0).get("amount"),id)==1,409,"订单状态不允许结算");
    }
    public BigDecimal estimate(BigDecimal distance) {
        require(distance != null && distance.compareTo(new BigDecimal("0.1")) >= 0 && distance.compareTo(new BigDecimal("200")) <= 0, 400, "模拟距离须为0.1至200公里");
        return new BigDecimal("10.00").add(distance.subtract(new BigDecimal("3")).max(BigDecimal.ZERO).multiply(new BigDecimal("2.00"))).setScale(2, RoundingMode.HALF_UP);
    }
    private Map<String,Object> raw(long id) {
        var rows = db.queryForList("SELECT * FROM ride_orders WHERE id=?", id);
        require(!rows.isEmpty(),404,"订单不存在"); return rows.get(0);
    }
    private void lockUser(long id) { db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class,id); }
    /** 行程占用判定：只有"进行中"(1-5)的单才占用运力；到达终点(6)/发起收款(7)挂后台，不阻塞新单。 */
    private int activeTrip(String column,long userId) {
        return db.queryForObject("SELECT COUNT(*) FROM ride_orders WHERE "+column+"=? AND status IN ('WAITING','ACCEPTED','PICKING_UP','ARRIVED','IN_PROGRESS')",Integer.class,userId);
    }
    @Transactional
    public Map<String,Object> create(User user, String city, String origin, String destination, BigDecimal distance) {
        role(user,"PASSENGER"); lockUser(user.id());
        require(activeTrip("passenger_id",user.id())==0,409,"请先完成进行中的行程");
        require(!origin.trim().equals(destination.trim()),400,"起点和终点不能相同");
        BigDecimal amount=estimate(distance);
        var key=new GeneratedKeyHolder();
        db.update(c->{ var p=c.prepareStatement("INSERT INTO ride_orders(passenger_id,city,origin_name,destination_name,distance_km,amount,status) VALUES (?,?,?,?,?,?,'WAITING')",new String[]{"id"});
            p.setLong(1,user.id());p.setString(2,city);p.setString(3,origin);p.setString(4,destination);p.setBigDecimal(5,distance);p.setBigDecimal(6,amount);return p;},key);
        long id=Objects.requireNonNull(key.getKey()).longValue(); event(id,user.id(),"CREATE");return raw(id);
    }
    public List<Map<String,Object>> list(User user) {
        if(user.role().equals("ADMIN")) return db.queryForList("SELECT * FROM ride_orders ORDER BY id DESC LIMIT 100");
        if(user.role().equals("DRIVER")) return db.queryForList("SELECT * FROM ride_orders WHERE driver_id=? ORDER BY id DESC LIMIT 100",user.id());
        return db.queryForList("SELECT * FROM ride_orders WHERE passenger_id=? ORDER BY id DESC LIMIT 100",user.id());
    }
    public List<Map<String,Object>> available(User user) {
        role(user,"DRIVER"); require(user.approved()&&user.online(),403,"请先通过审核并开启接单");
        return db.queryForList("SELECT id,city,origin_name,destination_name,distance_km,amount,status,created_at FROM ride_orders WHERE status='WAITING' ORDER BY id LIMIT 100");
    }
    public Map<String,Object> detail(User user,long id) {
        var o=raw(id);
        boolean own=((Number)o.get("passenger_id")).longValue()==user.id() || (o.get("driver_id")!=null&&((Number)o.get("driver_id")).longValue()==user.id());
        require(user.role().equals("ADMIN")||own,403,"无权查看此订单");return o;
    }
    @Transactional
    public Map<String,Object> action(User user,long id,String action) {
        if(action.equals("accept")) {
            role(user,"DRIVER");lockUser(user.id());
            var fresh=db.queryForMap("SELECT online,approved FROM ride_users WHERE id=?",user.id());
            require(Boolean.TRUE.equals(fresh.get("online"))&&Boolean.TRUE.equals(fresh.get("approved")),403,"请先通过审核并开启接单");
            var existing=raw(id);
            if(existing.get("driver_id")!=null&&((Number)existing.get("driver_id")).longValue()==user.id()&&existing.get("status").equals("ACCEPTED")) return existing;
            require(activeTrip("driver_id",user.id())==0,409,"请先完成当前进行中的行程");
            require(db.update("UPDATE ride_orders SET driver_id=?,status='ACCEPTED',version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status='WAITING'",user.id(),id)==1,409,"订单已被接走或状态已变化");
        } else {
            var o=detail(user,id); String from,to;
            if(Set.of("depart","arrive","start","finish","request-payment").contains(action)) {
                if(action.equals("request-payment")&&db.queryForObject("SELECT COUNT(*) FROM fare_order_quotes WHERE order_id=?",Integer.class,id)>0)
                    require(db.queryForObject("SELECT COUNT(*) FROM fare_bills WHERE order_id=?",Integer.class,id)==1,409,"请先完成实际账单结算");
                role(user,"DRIVER");require(o.get("driver_id")!=null&&((Number)o.get("driver_id")).longValue()==user.id(),403,"只能操作本人接单");
                from=switch(action){case "depart"->"ACCEPTED";case "arrive"->"PICKING_UP";case "start"->"ARRIVED";case "finish"->"IN_PROGRESS";default->"FINISHED";};
                to=switch(action){case "depart"->"PICKING_UP";case "arrive"->"ARRIVED";case "start"->"IN_PROGRESS";case "finish"->"FINISHED";default->"PAYMENT_REQUESTED";};
            } else if(action.equals("pay")) {
                require(db.queryForObject("SELECT COUNT(*) FROM fare_order_quotes WHERE order_id=?",Integer.class,id)==0,409,"计价订单请通过资金接口支付");
                role(user,"PASSENGER");require(((Number)o.get("passenger_id")).longValue()==user.id(),403,"只能支付本人订单");
                if(o.get("status").equals("PAID")) return o;
                from="PAYMENT_REQUESTED";to="PAID";
            } else if(action.equals("cancel")) {
                role(user,"PASSENGER");require(((Number)o.get("passenger_id")).longValue()==user.id(),403,"只能取消本人订单");
                from="WAITING";to="CANCELLED";
                if(o.get("status").equals(to)) return o;
            } else throw new ApiError.Failure(400,"未知订单操作");
            // 兼容旧联调页与统一司机端：arrive 允许从 ACCEPTED 直接跳到 ARRIVED，
            // 但新流程也允许先 DEPART_PICKUP 进入 PICKING_UP。
            if(action.equals("arrive")) {
                require(db.update("UPDATE ride_orders SET status=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status IN ('ACCEPTED','PICKING_UP')",to,id)==1,409,"订单状态不允许此操作，请刷新");
            } else {
                require(db.update("UPDATE ride_orders SET status=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status=?",to,id,from)==1,409,"订单状态不允许此操作，请刷新");
            }
        }
        event(id,user.id(),action);return raw(id);
    }
    public static boolean canCancel(User actor, String status) {
        return switch (status) {
            case "WAITING" -> actor.role().equals("PASSENGER") || actor.role().equals("ADMIN");
            case "ACCEPTED", "PICKING_UP", "ARRIVED" -> true;
            default -> false;
        };
    }

    @Transactional
    public Map<String,Object> cancel(User actor, long id, long version, String reason) {
        var current = locked(id);
        detail(actor, id);
        String previous = current.get("status").toString();
        if (previous.equals("CANCELLED")) return current;
        require(canCancel(actor, previous), 409, "当前状态不能取消订单");
        String note = reason == null ? "" : reason.strip();
        require(note.length() <= 200, 400, "取消原因不能超过200字");
        require(!note.isBlank() || actor.role().equals("PASSENGER")
                || (actor.role().equals("DRIVER") && previous.equals("ACCEPTED")), 400, "请填写取消原因");
        require(db.update("""
                UPDATE ride_orders SET status='CANCELLED',version=version+1,updated_at=CURRENT_TIMESTAMP
                WHERE id=? AND status=? AND version=?
                """, id, previous, version) == 1, 409, "订单已更新，请刷新后再确认");
        db.update("INSERT INTO ride_cancellation(order_id,actor_role,prior_status,reason,trace_id) VALUES (?,?,?,?,?)",
                id, actor.role(), previous, note, com.rh.common.trace.TraceContext.traceId());
        event(id, actor.id(), "cancel");
        return raw(id);
    }

    public Map<String,Object> locked(long id) {
        var rows = db.queryForList("SELECT * FROM ride_orders WHERE id=? FOR UPDATE", id);
        require(!rows.isEmpty(),404,"订单不存在");
        return rows.get(0);
    }

    private void event(long order,long actor,String action) { db.update("INSERT INTO ride_events(order_id,actor_id,action) VALUES (?,?,?)",order,actor,action); }
    @Transactional public void confirmPayment(long order) {
        var paid=db.queryForList("SELECT id FROM money_payments WHERE order_id=? AND status='SUCCESS'",order);
        require(!paid.isEmpty(),409,"缺少成功支付事实");
        var o=locked(order);if(o.get("status").equals("PAID"))return;
        require(db.update("UPDATE ride_orders SET status='PAID',version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND status IN ('FINISHED','PAYMENT_REQUESTED')",order)==1,409,"订单不允许支付确认");
        event(order,((Number)o.get("passenger_id")).longValue(),"PAYMENT_CONFIRMED");
    }
    @Transactional public void recordRefund(long order,String refund) {
        require(db.queryForObject("SELECT COUNT(*) FROM money_refunds WHERE id=? AND order_id=? AND status='SUCCESS'",Integer.class,refund,order)==1,409,"缺少退款事实");
        var paid = locked(order);
        require("PAID".equals(paid.get("status")),409,"只能同步已支付订单的退款");
        if (!db.queryForList("SELECT refund_id FROM ride_refund_receipt WHERE refund_id=? FOR UPDATE",refund).isEmpty()) return;
        db.update("INSERT INTO ride_refund_receipt(refund_id,order_id) VALUES (?,?)",refund,order);
        event(order,((Number)paid.get("passenger_id")).longValue(),"REFUND_CONFIRMED");
    }
    public List<Map<String,Object>> events(User user,long id) { detail(user,id);return db.queryForList("SELECT action,actor_id,created_at FROM ride_events WHERE order_id=? ORDER BY id",id); }
    /** 记录系统侧事件（如派单无可用司机）。只追加事件，不迁移订单状态。 */
    public void recordSystemEvent(long order,String action) { event(order,0L,action); }
    @Transactional
    public void online(User user,boolean online) {
        role(user,"DRIVER");lockUser(user.id());require(user.approved(),403,"司机尚未审核通过");
        require(online||activeTrip("driver_id",user.id())==0,409,"行程进行中，不能收车");
        db.update("UPDATE ride_users SET online=? WHERE id=?",online,user.id());
    }
}
