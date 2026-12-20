package cn.npu.ride;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.Map;

import static cn.npu.ride.ApiError.require;

/** 与调用方业务事务一起提交。站内信持久保存，断线重连后仍能查询。 */
@Service
public class Inbox {
    private final JdbcTemplate db;
    public Inbox(JdbcTemplate db) { this.db = db; }

    public void send(long recipient, String topic, String message, Long orderId) {
        db.update("INSERT INTO ride_messages(recipient,topic,content,order_id) VALUES (?,?,?,?)",
                recipient, topic, message, orderId);
    }

    public void admins(String topic, String message, Long orderId) {
        db.update("""
                INSERT INTO ride_messages(recipient,topic,content,order_id)
                SELECT id,?,?,? FROM ride_users WHERE role='ADMIN'
                """, topic, message, orderId);
    }

    public void parties(long order, String topic, String message) {
        db.update("""
                INSERT INTO ride_messages(recipient,topic,content,order_id)
                SELECT u.id,?,?,o.id FROM ride_orders o
                JOIN ride_users u ON u.id=o.passenger_id OR u.id=o.driver_id WHERE o.id=?
                """, topic, message, order);
    }

    public Map<String,Object> page(long user, Long before, boolean unread, int size) {
        require(size > 0 && size <= 50,400,"每页最多50条");
        var rows = db.queryForList("""
                SELECT id,topic,content,order_id,created_at,read_at FROM ride_messages
                WHERE recipient=? AND id<?
                """.stripTrailing() + (unread ? " AND read_at IS NULL" : "") + " ORDER BY id DESC LIMIT ?",
                user, before == null ? Long.MAX_VALUE : before, size + 1);
        return Map.of("items", rows.subList(0, Math.min(rows.size(), size)), "more", rows.size()>size,
                "unread", db.queryForObject("SELECT COUNT(*) FROM ride_messages WHERE recipient=? AND read_at IS NULL",Long.class,user));
    }

    public int read(long user, long id, boolean all) {
        return db.update("UPDATE ride_messages SET read_at=CURRENT_TIMESTAMP WHERE recipient=? AND read_at IS NULL AND id"
                + (all ? "<=?" : "=?"), user, id);
    }
}
