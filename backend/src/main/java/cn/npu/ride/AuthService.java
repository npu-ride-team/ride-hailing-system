package cn.npu.ride;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;

import static cn.npu.ride.ApiError.require;

@Service
public class AuthService {
    public record User(long id, String username, String role, boolean online, boolean approved, String nickname) {
    }

    private record Session(long userId, Instant expires, Instant idleUntil, String device) {
        boolean valid(Instant now) {
            return now.isBefore(expires) && now.isBefore(idleUntil);
        }
    }

    private final Clock clock;
    private final Duration idleTimeout;
    private static final Pattern USERNAME = Pattern.compile("[a-zA-Z0-9_]{3,40}");
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final JdbcTemplate db;
    private final String reservedAdmin;
    private final List<String> nicknameBlocklist;
    private final ObjectProvider<DriverPresence> presence;
    private final ObjectProvider<Inbox> inbox;

    public AuthService(JdbcTemplate db, @Value("${RIDE_ADMIN_USERNAME:admin}") String reservedAdmin,
        @Value("${RIDE_NICKNAME_BLOCKLIST:}") String blockedTerms, ObjectProvider<DriverPresence> presence,
        ObjectProvider<Inbox> inbox, Clock clock, @Value("${ride.auth.idle-timeout:30m}") Duration idleTimeout) {
        if (idleTimeout.isZero() || idleTimeout.isNegative()) {
            throw new IllegalArgumentException("空闲时限须为正数");
        }
        this.clock = clock;
        this.idleTimeout = idleTimeout;
        this.presence = presence;
        this.inbox = inbox;
        this.db = db;
        this.reservedAdmin = reservedAdmin;
        this.nicknameBlocklist = Arrays.stream(blockedTerms.split("[,，]")).map(AuthService::matchKey)
            .filter(term -> !term.isBlank()).distinct().toList();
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
        require(username != null && USERNAME.matcher(username).matches(), 400, "用户名须为 3–40 位英文字母、数字或下划线");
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
        if (value.isEmpty()) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "nickname", "请输入昵称");
        }
        if (nickname.codePoints().anyMatch(Character::isISOControl)) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "nickname", "昵称不能包含控制字符");
        }
        if (value.codePointCount(0, value.length()) > max) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "nickname", "昵称不能超过 " + max + " 个字符");
        }
        // 只用规范化后的文本比较，保留用户原始的大小写与全角字符。
        String key = matchKey(value);
        if (key.isBlank() || nicknameBlocklist.stream().anyMatch(key::contains)) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "nickname", "该昵称不可用，请换一个");
        }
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
        if (reservedAdmin.equalsIgnoreCase(username)) {
            throw new BizException(ErrorCode.RESOURCE_IN_USE, "用户名已被占用");
        }
        String name = nickname == null || nickname.isEmpty() ? null : validateNickname(nickname, role);
        try {
            db.update("INSERT INTO ride_users(username,password_hash,role) VALUES (?,?,?)", username,
                encoder.encode(password), role);
        } catch (DuplicateKeyException e) {
            // 输入时的可用性检查仅供提示，并发注册以数据库唯一约束为准。
            throw new BizException(ErrorCode.RESOURCE_IN_USE, "用户名已存在");
        }
        long id = db.queryForObject("SELECT id FROM ride_users WHERE username=?", Long.class, username);
        db.update("INSERT INTO ride_identity(user_id) VALUES (?)", id);
        if (name != null) {
            saveNickname(id, name);
        }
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
        inbox.getObject().send(user.id(), "个人资料", "昵称已更新", null);
        return find(user.id());
    }

    public void bootstrapAdmin(String username, String password) {
        require(password.length() >= 12, 400, "初始管理员密码至少12位");
        if (db.queryForObject("SELECT COUNT(*) FROM ride_users WHERE username=?", Integer.class, username) == 0) {
            db.update("INSERT INTO ride_users(username,password_hash,role,approved) VALUES (?,?, 'ADMIN',TRUE)",
                username, encoder.encode(password));
        }
    }

    // 登录和改密按同一用户行串行处理，防止用旧密码验过后在改密完成时又签发新会话。
    @Transactional
    public Map<String, Object> login(String username, String password) {
        require(password.getBytes(StandardCharsets.UTF_8).length <= 72, 400, "密码过长");
        var rows = db.queryForList("SELECT id,password_hash FROM ride_users WHERE username=? FOR UPDATE", username);
        require(!rows.isEmpty() && encoder.matches(password, (String)rows.get(0).get("password_hash")), 401,
            "用户名或密码错误");
        long id = ((Number)rows.get(0).get("id")).longValue();
        return issue(id);
    }

    @Transactional
    public Map<String, Object> loginByPhone(String phone, String role) {
        require("PASSENGER".equals(role) || "DRIVER".equals(role), 400, "仅乘客和司机可用手机号登录");
        var ids = db.queryForList("SELECT user_id FROM ride_identity WHERE phone=?", Long.class, phone);
        long id;
        if (ids.isEmpty()) {
            // 自动注册时不把手机号用作公开用户名，也不提供可猜测的初始密码。
            id = register("u_" + UUID.randomUUID().toString().replace("-", ""), UUID.randomUUID().toString(), role)
                .id();
            try {
                db.update("UPDATE ride_identity SET phone=?,has_password=FALSE WHERE user_id=?", phone, id);
            } catch (DuplicateKeyException e) {
                throw new ApiError.Failure(409, "该号码刚完成注册，请重新登录");
            }
        } else {
            id = ids.getFirst();
            db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, id);
            require(
                phone.equals(
                    db.queryForObject("SELECT phone FROM ride_identity WHERE user_id=? FOR UPDATE", String.class, id)),
                409, "该手机号绑定已变更");
            require(role.equals(find(id).role()), 403, "手机号与所选身份不符");
        }
        return issue(id);
    }

    private boolean enabled(long id) {
        return !Boolean.FALSE.equals(db.queryForObject(
            "SELECT COALESCE((SELECT enabled FROM ride_identity WHERE user_id=?),TRUE)", Boolean.class, id));
    }

    private Map<String, Object> issue(long id) {
        require(enabled(id), 403, "账号已停用，请联系管理员");
        var now = clock.instant();
        String token = UUID.randomUUID().toString() + UUID.randomUUID();
        String device = deviceName();
        db.update("INSERT INTO ride_login_events(user_id,device,logged_at) VALUES (?,?,?)", id, device,
            java.sql.Timestamp.from(now));
        sessions.put(sessionRef(token), new Session(id, now.plusSeconds(43200), now.plus(idleTimeout), device));
        return Map.of("token", token, "user", find(id), "expiresIn", 43200, "idleSeconds", idleTimeout.toSeconds());
    }

    @Transactional
    public void changePassword(User user, String currentPassword, String newPassword, String confirmPassword) {
        validatePassword(newPassword, "ADMIN".equals(user.role()) ? 12 : 8);
        if ("ADMIN".equals(user.role())) {
            require(newPassword.length() <= 20 && newPassword.matches(".*[a-zA-Z].*")
                && newPassword.matches(".*[0-9].*") && newPassword.matches(".*[^a-zA-Z0-9\\s].*"), 400,
                "管理员密码须为 12–20 位并含字母、数字及特殊字符");
        }
        require(newPassword.equals(confirmPassword), 400, "两次输入的新密码不一致");
        String hash =
            db.queryForObject("SELECT password_hash FROM ride_users WHERE id=? FOR UPDATE", String.class, user.id());
        if (db.queryForList("SELECT user_id FROM ride_identity WHERE user_id=? AND has_password=FALSE", user.id())
            .isEmpty()) {
            require(currentPassword != null && !currentPassword.isBlank(), 400, "请输入原密码");
            require(
                currentPassword.getBytes(StandardCharsets.UTF_8).length <= 72 && encoder.matches(currentPassword, hash),
                403, "原密码错误");
        } else {
            db.update("UPDATE ride_identity SET has_password=TRUE WHERE user_id=?", user.id());
        }
        require(!newPassword.equals(currentPassword), 400, "新密码不能与原密码相同");
        db.update("UPDATE ride_users SET password_hash=? WHERE id=?", encoder.encode(newPassword), user.id());
        inbox.getObject().send(user.id(), "账号安全", "密码已更新，已退出全部会话", null);
        invalidate(user);
    }

    public User user(String authorization) {
        require(authorization != null && authorization.startsWith("Bearer "), 401, "请先登录");
        User user = userByToken(authorization.substring(7));
        require(user != null, 401, "登录已失效，请重新登录");
        return user;
    }

    /** 票据只引用会话摘要，原始 Bearer 不进入推送缓存。 */
    public static String sessionRef(String token) {
        try {
            var sha = java.security.MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(sha.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 推送不延长会话。停用、改密、退出都从同一映射移除令牌。 */
    public boolean activeSession(String ref, String userId) {
        Session session = ref == null ? null : sessions.get(ref);
        return session != null && Long.toString(session.userId()).equals(userId) && session.valid(clock.instant());
    }

    /** 供统一身份过滤器使用：令牌无效时不抛业务异常，返回 {@code null}。 */
    public User userByToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        Session session = sessions.get(sessionRef(token));
        if (session == null || !session.valid(clock.instant()) || !enabled(session.userId())) {
            return null;
        }
        return find(session.userId());
    }

    // 心跳、订单轮询和站内信刷新不代表用户在操作。明确的交互只能延长空闲期，不能突破绝对期限。
    public void activity(String authorization) {
        require(extendActiveSession(authorization, user(authorization).id()), 401, "登录已失效，请重新登录");
    }

    public boolean extendActiveSession(String authorization, long userId) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return false;
        }
        var touched = sessions.computeIfPresent(sessionRef(authorization.substring(7)), (key, existing) -> {
            var now = clock.instant();
            if (!existing.valid(now)) {
                return null;
            }
            if (existing.userId() != userId) {
                return existing;
            }
            return new Session(existing.userId(), existing.expires(), now.plus(idleTimeout), existing.device());
        });
        return touched != null && touched.userId() == userId;
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 60000)
    public void removeExpired() {
        var now = clock.instant();
        sessions.entrySet().removeIf(e -> !e.getValue().valid(now));
    }

    private static String deviceName() {
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof org.springframework.web.context.request.ServletRequestAttributes a)) {
            return "应用登录";
        }
        String ua = String.valueOf(a.getRequest().getHeader("User-Agent"));
        String os =
            ua.contains("Android") ? "Android" : ua.matches(".*(iPhone|iPad).*") ? "iOS" : ua.contains("Windows")
                ? "Windows" : ua.contains("Macintosh") ? "macOS" : ua.contains("Linux") ? "Linux" : "其他系统";
        String browser = ua.contains("Edg/") ? "Edge" : ua.contains("Chrome/") ? "Chrome"
            : ua.contains("Firefox/") ? "Firefox" : ua.contains("Safari/") ? "Safari" : "客户端";
        return os + " " + browser;
    }

    record Device(String name, Instant login, boolean current) {
    }

    List<Device> devices(String bearer) {
        long id = user(bearer).id();
        String current = sessionRef(bearer.substring(7));
        return sessions.entrySet().stream()
            .filter(e -> e.getValue().userId() == id && e.getValue().valid(clock.instant()))
            .map(e -> new Device(e.getValue().device(), e.getValue().expires().minusSeconds(43200),
                current.equals(e.getKey())))
            .sorted(java.util.Comparator.comparing(Device::login).reversed()).toList();
    }

    void logoutOthers(String bearer) {
        long id = user(bearer).id();
        String current = sessionRef(bearer.substring(7));
        sessions.entrySet().removeIf(e -> e.getValue().userId() == id && !current.equals(e.getKey()));
    }

    void invalidate(User user) {
        if ("DRIVER".equals(user.role())) {
            presence.getObject().disconnect(user.id());
        }
        sessions.values().removeIf(session -> session.userId() == user.id());
    }

    @Transactional
    public void logout(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return;
        }
        String token = sessionRef(authorization.substring(7));
        Session session = sessions.get(token);
        if (session == null) {
            return;
        }
        long id = session.userId();
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, id);
        // 先取走当前令牌。过期窗口的退出不得影响司机后来登录的会话。
        session = sessions.remove(token);
        if (session == null || !session.valid(clock.instant())) {
            return;
        }
        if ("DRIVER".equals(find(id).role())) {
            presence.getObject().disconnect(id);
        }
    }

    public void verifyPassword(long id, String password) {
        require(password != null && password.getBytes(StandardCharsets.UTF_8).length <= 72, 400, "确认密码格式错误");
        require(encoder.matches(password,
            db.queryForObject("SELECT password_hash FROM ride_users WHERE id=?", String.class, id)), 403, "二次验证失败");
    }

    public static void role(User user, String role) {
        require(user.role().equals(role), 403, "无权执行此操作");
    }
}
