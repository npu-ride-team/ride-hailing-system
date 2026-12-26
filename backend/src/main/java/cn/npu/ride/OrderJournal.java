package cn.npu.ride;

import java.util.Map;
import java.util.Objects;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

/** 在原订单事务中保留历史身份、车辆与状态变更，不向对方复制手机号或证件。 */
@Service
public class OrderJournal {
    private final JdbcTemplate db;
    private final Inbox inbox;
    private static final Map<String,
        String> LABELS = Map.ofEntries(Map.entry("CREATE", "已发起叫车"), Map.entry("accept", "司机已接单"),
            Map.entry("depart", "司机正在接驾"), Map.entry("arrive", "司机已到上车点"), Map.entry("start", "行程已开始"),
            Map.entry("finish", "已到达目的地"), Map.entry("request-payment", "车费待支付，请在钱包核对"),
            Map.entry("cancel", "订单已取消，未收取费用"), Map.entry("interrupt", "管理员已提前结束行程"));

    public OrderJournal(JdbcTemplate db, Inbox inbox) {
        this.db = db;
        this.inbox = inbox;
    }

    private void snapshot(long id, long user) {
        db.update("""
            INSERT INTO ride_parties(order_id,party,display_name,plate_no,vehicle_type,vehicle_info)
            SELECT ?,u.role, COALESCE(NULLIF(a.real_name,''),NULLIF(p.nickname,''),u.username),
                   e.plate_no,e.vehicle_type,CONCAT_WS(' ',v.color,v.brand,v.model)
            FROM ride_users u LEFT JOIN ride_user_profiles p ON p.user_id=u.id
            LEFT JOIN driver_applications a ON a.driver_id=u.id AND a.state='APPROVED'
            LEFT JOIN driver_eligibility e ON e.driver_id=u.id LEFT JOIN ride_vehicles v ON v.plate_no=e.plate_no
            WHERE u.id=?
            """, id, user);
    }

    public void record(long id, long actor, String action, String prior, String reason) {
        if (action.equals("accept") || action.equals("CREATE")) {
            snapshot(id, actor);
        }
        if (action.equals("CREATE")) {
            db.update("""
                INSERT INTO ride_order_wishes(order_id,wishes)
                SELECT ?, wishes FROM ride_personal WHERE user_id=? AND wishes IS NOT NULL AND wishes<>''
                """, id, actor);
        }
        var key = new GeneratedKeyHolder();
        db.update(c -> {
            var ps = c.prepareStatement("INSERT INTO ride_events(order_id,actor_id,action) VALUES (?,?,?)",
                new String[] {"id"});
            ps.setLong(1, id);
            ps.setLong(2, actor);
            ps.setString(3, action);
            return ps;
        }, key);
        db.update("""
            INSERT INTO ride_audit(event_id,previous_state,current_state,note,actor_name,actor_role)
            SELECT ?,?,o.status,?,u.username,u.role FROM ride_users u JOIN ride_orders o ON o.id=? WHERE u.id=?
            """, Objects.requireNonNull(key.getKey()).longValue(), prior, reason, id, actor);
        if (LABELS.containsKey(action)) {
            inbox.parties(id, action.equals("request-payment") ? "账单" : "订单", "行程 #" + id + "，" + LABELS.get(action));
        }
    }

    public void recoveredPayment(long id) {
        db.update("INSERT INTO ride_events(order_id,actor_id,action) VALUES (?,0,'payment-restored')", id);
        db.update("""
            INSERT INTO ride_audit(event_id,previous_state,current_state,note,actor_name,actor_role)
            SELECT MAX(id),'PAYMENT_REQUESTED','PAID','按已有流水恢复订单状态','资金补查','SYSTEM'
            FROM ride_events WHERE order_id=? AND action='payment-restored'
            """, id);
    }
}
