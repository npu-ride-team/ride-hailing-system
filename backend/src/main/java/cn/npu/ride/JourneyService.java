package cn.npu.ride;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import cn.npu.ride.AuthService.User;

import static cn.npu.ride.ApiError.require;
import static cn.npu.ride.AuthService.role;

/** 订单参与人、行程中联系、评价和售后均以订单归属为准。 */
@Service
public class JourneyService {
    private final JdbcTemplate db;
    private final OrderService orders;
    private final OrderJournal journal;
    private final Inbox inbox;
    private static final Set<String> CONTACT = Set.of("ACCEPTED", "PICKING_UP", "ARRIVED", "IN_PROGRESS");

    public JourneyService(JdbcTemplate db, OrderService orders, OrderJournal journal, Inbox inbox) {
        this.db = db;
        this.orders = orders;
        this.journal = journal;
        this.inbox = inbox;
    }

    private static boolean canChat(User user, Map<String, Object> row) {
        return !"ADMIN".equals(user.role()) && row.get("driver_id") != null && CONTACT.contains(row.get("status"));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> view(User user, long id) {
        var o = orders.detail(user, id);
        boolean admin = "ADMIN".equals(user.role());
        var data = new LinkedHashMap<String, Object>();
        data.put("order", o);
        data.put("canChat", canChat(user, o));
        data.put("canCancel", OrderService.canCancel(user, o.get("status").toString()));
        String privateFields = admin ? ",u.username,i.phone,i.real_name" : "";
        data.put("parties", db.queryForList("""
            SELECT u.role,u.id,COALESCE(s.display_name,CONCAT('#',u.id)) AS display_name,
                   s.plate_no,s.vehicle_info,s.vehicle_type,
                   CASE WHEN COALESCE(p.visible_avatar,TRUE) THEN i.avatar_id END AS avatar_id
            """ + privateFields + """
             FROM ride_users u LEFT JOIN ride_parties s ON s.order_id=? AND s.party=u.role
             LEFT JOIN ride_identity i ON i.user_id=u.id
             LEFT JOIN ride_privacy p ON p.user_id=u.id
             WHERE u.id=? OR u.id=? ORDER BY u.role
            """, id, o.get("passenger_id"), o.get("driver_id")));
        data.put("events", db.queryForList("""
            SELECT e.action,e.created_at,COALESCE(a.actor_role,u.role) AS actor_role,
                   a.previous_state,a.current_state,a.note
            """ + (admin ? ",e.actor_id,COALESCE(a.actor_name,u.username) AS actor_name" : "") + """
              FROM ride_events e LEFT JOIN ride_audit a ON a.event_id=e.id
              LEFT JOIN ride_users u ON u.id=e.actor_id WHERE e.order_id=? ORDER BY e.id
            """, id));
        data.put("driverReviews",
            db.queryForList("SELECT rating,comment_text,created_at FROM ride_driver_reviews WHERE order_id=?", id));
        data.put("reviews",
            db.queryForList("SELECT rating,comment_text,created_at FROM ride_reviews WHERE order_id=?", id));
        data.put("cases", admin ? db.queryForList("SELECT * FROM ride_cases WHERE order_id=? ORDER BY id DESC", id) : db
            .queryForList("SELECT * FROM ride_cases WHERE order_id=? AND submitter=? ORDER BY id DESC", id, user.id()));
        data.put("cancellation",
            db.queryForList("SELECT prior_status,reason,actor_role FROM ride_cancellation WHERE order_id=?", id));
        var rules = db.queryForList("""
            SELECT r.* FROM fare_order_quotes f JOIN fare_quotes q ON q.id=f.quote_id
            JOIN fare_rules r ON r.id=q.rule_id WHERE f.order_id=?
            """, id);
        if (!rules.isEmpty()) {
            data.put("rule", rules.getFirst());
            if (o.get("actual_km") instanceof BigDecimal km && o.get("actual_minutes") instanceof BigDecimal min) {
                data.put("calculation", PricingService.details(rules.getFirst(), km, min));
            }
        }
        return data;
    }

    public Object chat(User user, long id, long since) {
        require(canChat(user, orders.detail(user, id)), 403, "仅接单后至行程结束前可联系对方");
        return db.queryForList("""
            SELECT id,sender,content,created_at FROM ride_chat
            WHERE order_id=? AND id>? ORDER BY id LIMIT 100
            """, id, since);
    }

    @Transactional
    public void send(User user, long id, String message) {
        orders.locked(id);
        var o = orders.detail(user, id);
        require(canChat(user, o), 403, "行程已结束或无权联系");
        db.update("INSERT INTO ride_chat(order_id,sender,content) VALUES (?,?,?)", id, user.id(), message.strip());
        var peer = (Number)o.get(user.role().equals("DRIVER") ? "passenger_id" : "driver_id");
        inbox.send(peer.longValue(), "行程联系", "行程 #" + id + " 有一条新消息", id);
    }

    @Transactional
    public void review(User user, long id, int rating, String text) {
        require(java.util.Set.of("PASSENGER", "DRIVER").contains(user.role()), 403, "仅行程双方可评价");
        orders.locked(id);
        var o = orders.detail(user, id);
        require("PAID".equals(o.get("status")) && o.get("driver_id") != null, 409, "请在完成支付后评价");
        if ("DRIVER".equals(user.role())) {
            require(db.queryForList("SELECT order_id FROM ride_driver_reviews WHERE order_id=?", id).isEmpty(), 409,
                "本单已经评价");
            db.update("INSERT INTO ride_driver_reviews(order_id,rating,comment_text) VALUES (?,?,?)", id, rating,
                text.strip());
            inbox.send(((Number)o.get("passenger_id")).longValue(), "乘车评价", "行程 #" + id + " 收到 " + rating + " 星评价", id);
            journal.record(id, user.id(), "review", "PAID", null);
            return;
        }
        require(db.queryForList("SELECT order_id FROM ride_reviews WHERE order_id=?", id).isEmpty(), 409, "本单已经评价");
        db.update("INSERT INTO ride_reviews(order_id,rating,comment_text) VALUES (?,?,?)", id, rating, text.strip());
        inbox.send(((Number)o.get("driver_id")).longValue(), "服务评价", "行程 #" + id + " 收到 " + rating + " 星评价", id);
        journal.record(id, user.id(), "review", "PAID", null);
    }

    @Transactional
    public void submit(User user, long id, String category, String note) {
        require(!"ADMIN".equals(user.role()), 403, "请使用订单参与人账号");
        orders.locked(id);
        var o = orders.detail(user, id);
        String state = o.get("status").toString();
        require(!"WAITING".equals(state), 409, "尚无司机接单，可重新匹配或取消");
        if ("BILL".equals(category)) {
            require(o.get("bill_id") != null, 409, "尚无实际账单");
        }
        if ("INCIDENT".equals(category)) {
            require(CONTACT.contains(state), 409, "当前无法上报在途异常");
        }
        require(db.queryForList("""
            SELECT id FROM ride_cases WHERE order_id=? AND submitter=? AND category=? AND state='OPEN'
            """, id, user.id(), category).isEmpty(), 409, "已有同类问题待处理，请勿重复提交");
        db.update("INSERT INTO ride_cases(order_id,submitter,category,note,state) VALUES (?,?,?,?,'OPEN')", id,
            user.id(), category, note.strip());
        journal.record(id, user.id(), "case-open", state, null);
        inbox.admins("售后待处理", "行程 #" + id + " 有新的问题需要核实", id);
    }

    @Transactional
    public void resolve(User admin, long id, long caseId, String result, String note, BigDecimal revised,
        BigDecimal expectedAmount) {
        role(admin, "ADMIN");
        var o = orders.locked(id);
        String status = o.get("status").toString();
        var rows = db.queryForList("SELECT * FROM ride_cases WHERE id=? AND order_id=? AND state='OPEN' FOR UPDATE",
            caseId, id);
        require(!rows.isEmpty(), 409, "该问题已处理或不存在");
        var issue = rows.getFirst();
        BigDecimal previous = null;
        if ("CORRECTED".equals(result)) {
            require("BILL".equals(issue.get("category")), 409, "仅账单申诉可更正费用");
            require(revised != null && revised.signum() > 0 && revised.scale() <= 2, 400, "请输入正数金额，最多两位小数");
            require(Set.of("FINISHED", "PAYMENT_REQUESTED").contains(status), 409, "已支付请走退款核对，不可覆盖原账单");
            require(db.queryForList("""
                SELECT id FROM money_payments WHERE order_id=? AND status IN ('SUCCESS','UNKNOWN','PENDING')
                """, id).isEmpty(), 409, "存在已支付或核对中的支付，暂不能更正");
            previous = (BigDecimal)o.get("amount");
            require(expectedAmount == null || previous.compareTo(expectedAmount) == 0, 409, "账单金额已变化，请刷新后重新确认");
            require(previous.compareTo(revised) != 0, 409, "金额未变化");
            require(
                db.update("UPDATE fare_bills SET amount=? WHERE order_id=? AND amount=?", revised, id, previous) == 1,
                409, "账单不一致，请先核对");
            db.update("UPDATE ride_orders SET amount=?,version=version+1,updated_at=CURRENT_TIMESTAMP WHERE id=?",
                revised, id);
            inbox.parties(id, "账单更正", "行程 #" + id + " 已从 " + previous + " 元更正为 " + revised + " 元，请核对后支付");
        } else {
            require(revised == null && expectedAmount == null, 400, "仅更正账单时填写金额");
        }
        db.update("""
            UPDATE ride_cases SET reviewer=?,resolution=?,state=?,previous_amount=?,revised_amount=?,
            closed_at=CURRENT_TIMESTAMP WHERE id=?
            """, admin.id(), note.strip(), result, previous, revised, caseId);
        journal.record(id, admin.id(), "case-close", status, "工单 #" + caseId + "，" + result);
        inbox.send(((Number)issue.get("submitter")).longValue(), "售后回复", "行程 #" + id + " 的问题已回复，请查看处理记录", id);
    }
}
