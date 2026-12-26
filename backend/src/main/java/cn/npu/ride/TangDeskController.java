package cn.npu.ride;

import java.sql.Statement;
import java.sql.Types;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.ride.ApiError.require;

/** 独立客服对话。司机与乘客即使关联同一订单，也不能互看对方的工单。 */
@RestController
@RequestMapping("/api/tang/tickets")
public class TangDeskController {
    private final JdbcTemplate db;
    private final AuthService auth;
    private final OrderHistoryService history;
    private final Inbox inbox;

    public TangDeskController(JdbcTemplate db, AuthService auth, OrderHistoryService history, Inbox inbox) {
        this.db = db;
        this.auth = auth;
        this.history = history;
        this.inbox = inbox;
    }

    public record Ticket(long id, String role, String orderId, String subject, String state, long updated,
        Integer rating) {
    }

    public record Message(long id, String sender, String content, long sent) {
    }

    public record ThreadView(String state, Integer rating, List<Message> messages) {
    }

    public record Request(@Positive Long orderId, @Size(max = 600) String text, boolean close,
        @Min(1) @Max(5) Integer rating) {
    }

    private record Access(long owner, Long orderId, String state, Integer rating) {
    }

    @GetMapping
    public List<Ticket> list(@RequestHeader(value = "Authorization", required = false) String token) {
        var user = auth.user(token);
        boolean admin = "ADMIN".equals(user.role());
        return db.query("""
            SELECT * FROM ride_support_ticket WHERE owner_id=? OR ?=TRUE
            ORDER BY CASE WHEN state='CLOSED' THEN 1 ELSE 0 END,updated_ms DESC,id DESC LIMIT 80
            """,
            (rs, i) -> new Ticket(rs.getLong("id"), rs.getString("owner_role"), rs.getString("order_id"),
                rs.getString("subject"), rs.getString("state"), rs.getLong("updated_ms"),
                rs.getObject("rating", Integer.class)),
            user.id(), admin);
    }

    private Access access(AuthService.User user, long id, boolean lock) {
        var rows =
            db.query(
                "SELECT * FROM ride_support_ticket WHERE id=? AND (owner_id=? OR ?=TRUE)" + (lock ? " FOR UPDATE" : ""),
                (rs, i) -> new Access(rs.getLong("owner_id"), rs.getObject("order_id", Long.class),
                    rs.getString("state"), rs.getObject("rating", Integer.class)),
                id, user.id(), "ADMIN".equals(user.role()));
        require(!rows.isEmpty(), 404, "未找到工单");
        return rows.getFirst();
    }

    @GetMapping("/{id}")
    @Transactional(readOnly = true)
    public ThreadView view(@RequestHeader(value = "Authorization", required = false) String token,
        @PathVariable long id) {
        var ticket = access(auth.user(token), id, false);
        var messages = db.query("SELECT * FROM ride_support_message WHERE ticket_id=? ORDER BY id DESC LIMIT 100",
            (rs, i) -> new Message(rs.getLong("id"), rs.getString("sender_role"), rs.getString("content"),
                rs.getLong("sent_ms")),
            id);
        Collections.reverse(messages);
        return new ThreadView(ticket.state(), ticket.rating(), messages);
    }

    @PostMapping
    @Transactional
    public Map<String, Long> create(@RequestHeader(value = "Authorization", required = false) String token,
        @Valid @RequestBody Request data) {
        var user = auth.user(token);
        require(!"ADMIN".equals(user.role()), 403, "请在客服工作台选择会话");
        require(!data.close() && data.rating() == null && data.text() != null && !data.text().isBlank(), 400, "请填写问题");
        if (data.orderId() != null) {
            history.detail(user, data.orderId());
        }
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, user.id());
        require(db.queryForObject("SELECT COUNT(*) FROM ride_support_ticket WHERE owner_id=? AND state<>'CLOSED'",
            Integer.class, user.id()) < 8, 409, "请在已有的会话内补充问题");
        var keys = new GeneratedKeyHolder();
        long now = System.currentTimeMillis();
        String text = data.text().strip();
        db.update(conn -> {
            var stmt = conn.prepareStatement("""
                INSERT INTO ride_support_ticket(owner_id,owner_role,order_id,subject,state,updated_ms)
                VALUES(?,?,?,?,'WAITING',?)
                """, Statement.RETURN_GENERATED_KEYS);
            stmt.setLong(1, user.id());
            stmt.setString(2, user.role());
            stmt.setObject(3, data.orderId(), Types.BIGINT);
            stmt.setString(4,
                text.substring(0, text.offsetByCodePoints(0, Math.min(60, text.codePointCount(0, text.length())))));
            stmt.setLong(5, now);
            return stmt;
        }, keys);
        long id = keys.getKey().longValue();
        write(user, id, text, now);
        inbox.admins("客服咨询", "工单 #" + id + " 等待回复，请查看唐小天客服工作台。", data.orderId());
        return Map.of("id", id);
    }

    private void write(AuthService.User user, long id, String text, long now) {
        db.update("""
            INSERT INTO ride_support_message(ticket_id,sender_id,sender_role,content,sent_ms)
            VALUES(?,?,?,?,?)
            """, id, user.id(), user.role(), text.strip(), now);
    }

    @PostMapping("/{id}")
    @Transactional
    public Map<String, Long> reply(@RequestHeader(value = "Authorization", required = false) String token,
        @PathVariable long id, @Valid @RequestBody Request data) {
        var user = auth.user(token);
        var ticket = access(user, id, true);
        boolean admin = "ADMIN".equals(user.role());
        if (data.rating() != null) {
            require(!admin && "CLOSED".equals(ticket.state()) && ticket.rating() == null, 409, "仅能在结单后评价一次");
            db.update("UPDATE ride_support_ticket SET rating=? WHERE id=?", data.rating(), id);
        } else {
            require(!"CLOSED".equals(ticket.state()), 409, "本次服务已结束");
            require(admin || !data.close(), 403, "仅客服可以结单");
            require(data.text() != null && !data.text().isBlank(), 400, "请填写回复内容");
            long now = System.currentTimeMillis();
            write(user, id, data.text(), now);
            String state = admin ? (data.close() ? "CLOSED" : "REPLIED") : "WAITING";
            db.update("UPDATE ride_support_ticket SET state=?,updated_ms=? WHERE id=?", state, now, id);
            if (admin) {
                inbox.send(ticket.owner(), "客服回复", "工单 #" + id + " 有新回复，请查看唐小天。", ticket.orderId());
            } else {
                inbox.admins("客服咨询", "工单 #" + id + " 有新消息。", ticket.orderId());
            }
        }
        return Map.of("id", id);
    }
}
