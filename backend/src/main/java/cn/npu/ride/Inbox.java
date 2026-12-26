package cn.npu.ride;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static cn.npu.ride.ApiError.require;

/** 与调用方业务事务一起提交。站内信持久保存，断线重连后仍能查询。 */
@Service
public class Inbox {
    // 旧消息未存分类。查询和批量已读共用标题规则，支付与退款优先于关联订单号。
    private static final String CATEGORY = """
        CASE
          WHEN topic LIKE '%支付%' OR topic LIKE '%账单%' OR topic LIKE '%余额%' OR topic LIKE '%退款%'
            OR topic LIKE '%提现%' OR topic LIKE '%钱包%' OR topic LIKE '%充值%' OR topic LIKE '%结算%'
            THEN 'WALLET'
          WHEN topic LIKE '%资料%' OR topic LIKE '%头像%' OR topic LIKE '%账号%' OR topic LIKE '%密码%'
            OR topic LIKE '%手机%' OR topic IN ('资质审核','车辆档案','运营资格')
            THEN 'ACCOUNT'
          WHEN topic IN ('客服咨询','客服回复') THEN 'NOTICE'
          WHEN order_id IS NOT NULL OR topic LIKE '%行程%' OR topic LIKE '%订单%' OR topic LIKE '%预约%'
            OR topic LIKE '%评价%' OR topic LIKE '%售后%' THEN 'TRIP'
          ELSE 'NOTICE'
        END
        """;
    private static final Set<String> CATEGORIES = Set.of("ALL", "TRIP", "WALLET", "ACCOUNT", "NOTICE");
    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate messages;

    public Inbox(JdbcTemplate db) {
        this.db = db;
        this.messages = new NamedParameterJdbcTemplate(db);
    }

    public void send(long recipient, String topic, String message, Long orderId) {
        db.update("INSERT INTO ride_messages(recipient,topic,content,order_id) VALUES (?,?,?,?)", recipient, topic,
            message, orderId);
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

    private static String filter(String q, String category, Long orderId, MapSqlParameterSource args) {
        String query = q == null ? "" : q.strip();
        require(query.codePointCount(0, query.length()) <= 64, 400, "消息搜索最多输入64个字符");
        String type = category == null ? "ALL" : category.strip();
        require(CATEGORIES.contains(type), 400, "消息分类无效");
        String condition = "1=1";
        if (orderId != null) {
            require(orderId > 0, 400, "订单号必须是正整数");
            condition += " AND order_id=:orderId";
            args.addValue("orderId", orderId);
        }
        if (!"ALL".equals(type)) {
            condition += " AND " + CATEGORY + " = :category";
            args.addValue("category", type);
        }
        if (!query.isEmpty()) {
            condition += """
                 AND (topic LIKE :pattern ESCAPE '!' OR content LIKE :pattern ESCAPE '!'
                      OR CONCAT('',order_id) LIKE :pattern ESCAPE '!')
                """;
            args.addValue("pattern", "%" + query.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        return condition;
    }

    public Map<String, Object> page(long user, Long before, boolean unread, int size) {
        return page(user, before, unread, size, "", "ALL");
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> page(long user, Long before, boolean unread, int size, String q, String category) {
        return page(user, before, unread, size, q, category, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, Object> page(long user, Long before, boolean unread, int size, String q, String category,
        Long orderId) {
        require(size > 0 && size <= 50, 400, "每页最多50条");
        var args = new MapSqlParameterSource("user", user).addValue("before", before == null ? Long.MAX_VALUE : before)
            .addValue("limit", size + 1);
        String where = filter(q, category, orderId, args);
        var rows = messages.queryForList("""
            SELECT id,topic,content,order_id,created_at,read_at, %s AS category FROM ride_messages
            WHERE recipient=:user AND id<:before %s AND %s
            ORDER BY id DESC LIMIT :limit
            """.formatted(CATEGORY, unread ? "AND read_at IS NULL" : "", where), args);
        // 未读统计取完整筛选范围，不随翻页游标缩小。
        var counts = messages.queryForMap("""
            SELECT COUNT(*) AS total, COUNT(CASE WHEN %s THEN 1 END) AS matched
            FROM ride_messages WHERE recipient=:user AND read_at IS NULL
            """.formatted(where), args);
        var result = new LinkedHashMap<String, Object>();
        result.put("items", rows.subList(0, Math.min(rows.size(), size)));
        result.put("more", rows.size() > size);
        result.put("unread", counts.get("total"));
        result.put("matchedUnread", counts.get("matched"));
        if (orderId != null) {
            result.put("orderId", orderId.toString());
        }
        return result;
    }

    public int read(long user, long id, boolean all) {
        return read(user, id, all, "", "ALL");
    }

    public int read(long user, long id, boolean through, String q, String category) {
        return read(user, id, through, q, category, null);
    }

    public int read(long user, long id, boolean through, String q, String category, Long orderId) {
        var args = new MapSqlParameterSource("user", user).addValue("id", id);
        String scope = through ? "id<=:id AND " + filter(q, category, orderId, args) : "id=:id";
        return messages.update("""
            UPDATE ride_messages SET read_at=CURRENT_TIMESTAMP
            WHERE recipient=:user AND read_at IS NULL AND
            """ + scope, args);
    }
}
