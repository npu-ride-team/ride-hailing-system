package cn.npu.ride;

import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static cn.npu.ride.ApiError.require;

@Service
public class AuthService {
    public record User(long id, String username, String role, boolean online, boolean approved, String nickname) {}
    private record Session(long userId, Instant expires) {}
    private static final Pattern USERNAME = Pattern.compile("[a-zA-Z0-9_]{3,40}");
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final JdbcTemplate db;
    private final String reservedAdmin;
    private final List<String> nicknameBlocklist;

    public AuthService(JdbcTemplate db, @Value("${RIDE_ADMIN_USERNAME:admin}") String reservedAdmin,
                       @Value("${RIDE_NICKNAME_BLOCKLIST:}") String blockedTerms) {
        this.db = db;
        this.reservedAdmin = reservedAdmin;
        this.nicknameBlocklist = Arrays.stream(blockedTerms.split("[,，]"))
                .map(AuthService::matchKey).filter(term -> !term.isBlank()).distinct().toList();
    }

    public User find(long id) {
        return db.queryForObject("""
                SELECT u.id, u.username, u.role, u.online, u.approved, COALESCE(p.nickname, '') AS nickname
                FROM ride_users u LEFT JOIN ride_user_profiles p ON p.user_id = u.id
                WHERE u.id = ?
                """, (r, n) -> new User(r.getLong("id"), r.getString("username"), r.getString("role"),
                r.getBoolean("online"), r.getBoolean("approved"), r.getString("nickname")), id);
    }

    private static void validateUsername(String username) {
        require(username != null && USERNAME.matcher(username).matches(),
                400, "用户名须为 3–40 位英文字母、数字或下划线");
    }

    private static void validatePassword(String password, int minimum) {
        require(password != null && !password.isBlank(), 400, "密码不能为空或全为空格");
        require(password.codePointCount(0, password.length()) >= minimum, 400, "密码至少需要 " + minimum + " 位");
        require(password.getBytes(StandardCharsets.UTF_8).length <= 72, 400, "密码的 UTF-8 编码不能超过 72 字节");
    }

    private static String matchKey(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
    }

    private String validateNickname(String nickname, String role) {
        int max = "ADMIN".equals(role) ? 20 : 12;
        String value = nickname == null ? "" : nickname.strip();
        if (value.isEmpty()) throw BizException.ofField(ErrorCode.INVALID_PARAM, "nickname", "请输入昵称");
        if (nickname.codePoints().anyMatch(Character::isISOControl))
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "nickname", "昵称不能包含控制字符");
        if (value.codePointCount(0, value.length()) > max)
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "nickname", "昵称不能超过 " + max + " 个字符");
        // 只用规范化后的文本比较，保留用户原始的大小写与全角字符。
        String key = matchKey(value);
        if (key.isBlank() || nicknameBlocklist.stream().anyMatch(key::contains))
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "nickname", "该昵称不可用，请换一个");
        return value;
    }

    public boolean usernameAvailable(String username) {
        validateUsername(username);
        return !reservedAdmin.equalsIgnoreCase(username)
                && db.queryForObject("SELECT COUNT(*) FROM ride_users WHERE username=?", Integer.class, username) == 0;
    }

    @Transactional
    public User register(String username, String password, String role) {
        return register(username, password, role, null, null);
    }

    @Transactional
    public User register(String username, String password, String role, String nickname, String confirmPassword) {
        validateUsername(username);
        validatePassword(password, 8);
        require(confirmPassword == null || password.equals(confirmPassword), 400, "两次输入的密码不一致");
        require("PASSENGER".equals(role) || "DRIVER".equals(role), 400, "只能注册乘客或司机");
        // 即使首次启动未提供管理员密码，也不允许普通账号抢先占用管理员用户名。
        if (reservedAdmin.equalsIgnoreCase(username))
            throw new BizException(ErrorCode.RESOURCE_IN_USE, "用户名已被占用");
        String name = nickname == null || nickname.isEmpty() ? null : validateNickname(nickname, role);
        try {
            db.update("INSERT INTO ride_users(username,password_hash,role) VALUES (?,?,?)",
                    username, encoder.encode(password), role);
        } catch (DuplicateKeyException e) {
            // 输入时的可用性检查仅供提示，并发注册以数据库唯一约束为准。
            throw new BizException(ErrorCode.RESOURCE_IN_USE, "用户名已存在");
        }
        long id = db.queryForObject("SELECT id FROM ride_users WHERE username=?", Long.class, username);
        if (name != null) saveNickname(id, name);
        return find(id);
    }

    private void saveNickname(long id, String nickname) {
        db.update("""
                INSERT INTO ride_user_profiles(user_id, nickname) VALUES (?, ?)
                ON DUPLICATE KEY UPDATE nickname=?
                """, id, nickname, nickname);
    }

    @Transactional
    public User updateNickname(User user, String nickname) {
        saveNickname(user.id(), validateNickname(nickname, user.role()));
        return find(user.id());
    }

    public void bootstrapAdmin(String username, String password) {
        require(password.length() >= 12, 400, "初始管理员密码至少12位");
        if (db.queryForObject("SELECT COUNT(*) FROM ride_users WHERE username=?", Integer.class, username) == 0)
            db.update("INSERT INTO ride_users(username,password_hash,role,approved) VALUES (?,?, 'ADMIN',TRUE)", username, encoder.encode(password));
    }
    // 登录和改密按同一用户行串行处理，防止用旧密码验过后在改密完成时又签发新会话。
    @Transactional
    public Map<String,Object> login(String username, String password) {
        require(password.getBytes(StandardCharsets.UTF_8).length <= 72, 400, "密码过长");
        var rows = db.queryForList("SELECT id,password_hash FROM ride_users WHERE username=? FOR UPDATE", username);
        require(!rows.isEmpty() && encoder.matches(password, (String)rows.get(0).get("password_hash")), 401, "用户名或密码错误");
        long id = ((Number)rows.get(0).get("id")).longValue();
        sessions.entrySet().removeIf(e -> e.getValue().expires().isBefore(Instant.now()));
        String token = UUID.randomUUID().toString() + UUID.randomUUID();
        sessions.put(token, new Session(id, Instant.now().plusSeconds(43200)));
        return Map.of("token", token, "user", find(id), "expiresIn", 43200);
    }
    @Transactional
    public void changePassword(User user, String currentPassword, String newPassword, String confirmPassword) {
        validatePassword(newPassword, "ADMIN".equals(user.role()) ? 12 : 8);
        require(newPassword.equals(confirmPassword), 400, "两次输入的新密码不一致");
        require(currentPassword != null && !currentPassword.isBlank(), 400, "请输入原密码");
        String hash = db.queryForObject("SELECT password_hash FROM ride_users WHERE id=? FOR UPDATE",
                String.class, user.id());
        require(currentPassword.getBytes(StandardCharsets.UTF_8).length <= 72 && encoder.matches(currentPassword, hash),
                403, "原密码错误");
        require(!newPassword.equals(currentPassword), 400, "新密码不能与原密码相同");
        db.update("UPDATE ride_users SET password_hash=? WHERE id=?", encoder.encode(newPassword), user.id());
        sessions.values().removeIf(session -> session.userId() == user.id());
    }

    public User user(String authorization) {
        require(authorization != null && authorization.startsWith("Bearer "), 401, "请先登录");
        User user = userByToken(authorization.substring(7));
        require(user != null, 401, "登录已失效，请重新登录");
        return user;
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
        require(password!=null&&password.getBytes(StandardCharsets.UTF_8).length<=72,400,"确认密码格式错误");
        require(encoder.matches(password,db.queryForObject("SELECT password_hash FROM ride_users WHERE id=?",String.class,id)),403,"二次验证失败");
    }
    public static void role(User user, String role) { require(user.role().equals(role), 403, "无权执行此操作"); }
}
