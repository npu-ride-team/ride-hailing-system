package cn.npu.ride;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import static cn.npu.ride.ApiError.require;

@Service
public class AuthService {
    public record User(long id, String username, String role, boolean online, boolean approved) {}
    private record Session(long userId, Instant expires) {}
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final JdbcTemplate db;
    public AuthService(JdbcTemplate db) { this.db = db; }
    public User find(long id) {
        return db.queryForObject("SELECT * FROM ride_users WHERE id=?", (r,n) -> new User(r.getLong("id"), r.getString("username"), r.getString("role"), r.getBoolean("online"), r.getBoolean("approved")), id);
    }
    public User register(String username, String password, String role) {
        require(password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 72, 400, "密码UTF-8编码不能超过72字节");
        require(Set.of("PASSENGER", "DRIVER").contains(role), 400, "只能注册乘客或司机");
        try { db.update("INSERT INTO ride_users(username,password_hash,role) VALUES (?,?,?)", username, encoder.encode(password), role); }
        catch (org.springframework.dao.DuplicateKeyException e) { throw new ApiError.Failure(409, "用户名已存在"); }
        return find(db.queryForObject("SELECT id FROM ride_users WHERE username=?", Long.class, username));
    }
    public void bootstrapAdmin(String username, String password) {
        require(password.length() >= 12, 400, "初始管理员密码至少12位");
        if (db.queryForObject("SELECT COUNT(*) FROM ride_users WHERE username=?", Integer.class, username) == 0)
            db.update("INSERT INTO ride_users(username,password_hash,role,approved) VALUES (?,?, 'ADMIN',TRUE)", username, encoder.encode(password));
    }
    public Map<String,Object> login(String username, String password) {
        require(password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 72, 400, "密码过长");
        var rows = db.queryForList("SELECT id,password_hash FROM ride_users WHERE username=?", username);
        require(!rows.isEmpty() && encoder.matches(password, (String)rows.get(0).get("password_hash")), 401, "用户名或密码错误");
        long id = ((Number)rows.get(0).get("id")).longValue();
        sessions.entrySet().removeIf(e -> e.getValue().expires().isBefore(Instant.now()));
        String token = UUID.randomUUID().toString() + UUID.randomUUID();
        sessions.put(token, new Session(id, Instant.now().plusSeconds(43200)));
        return Map.of("token", token, "user", find(id), "expiresIn", 43200);
    }
    public User user(String authorization) {
        require(authorization != null && authorization.startsWith("Bearer "), 401, "请先登录");
        User session = userByToken(authorization.substring(7));
        require(session != null,401,"登录已失效，请重新登录");
        return session;
    }

    /** 供统一身份过滤器使用：令牌无效时不抛业务异常，返回 {@code null}。 */
    public User userByToken(String token) {
        if (token == null || token.isBlank()) return null;
        Session session = sessions.get(token);
        if (session == null || session.expires().isBefore(Instant.now())) return null;
        return find(session.userId());
    }
    public void logout(String authorization) { if (authorization != null) sessions.remove(authorization.replaceFirst("^Bearer ", "")); }
    public void verifyPassword(long id,String password) {
        require(password!=null&&password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=72,400,"确认密码格式错误");
        require(encoder.matches(password,db.queryForObject("SELECT password_hash FROM ride_users WHERE id=?",String.class,id)),403,"二次验证失败");
    }
    public static void role(User user, String role) { require(user.role().equals(role), 403, "无权执行此操作"); }
}
