package cn.npu.ride;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static cn.npu.ride.ApiError.require;

@RestController
@RequestMapping("/api")
public class IdentityController {
    private final AuthService auth;
    private final JdbcTemplate db;
    private final PhoneCodes codes;
    private final IdentityImages images;
    private final Inbox inbox;

    public IdentityController(AuthService auth, JdbcTemplate db, PhoneCodes codes, IdentityImages images, Inbox inbox) {
        this.auth = auth;
        this.db = db;
        this.codes = codes;
        this.images = images;
        this.inbox = inbox;
    }

    public record Phone(String phone, String code, String role) {}
    public record Photo(String image) {}
    public record Contact(@NotBlank @Size(max=40) String name, @NotBlank @Email @Size(max=120) String email) {}
    public record Profile(String phone, String name, String email, String avatarId, boolean hasPassword) {}

    @PostMapping("/auth/sms/send")
    public Map<String, Integer> send(@RequestBody Phone request) {
        codes.send(request.phone(), "LOGIN");
        return Map.of("retrySeconds", 60, "expiresIn", 300);
    }

    @PostMapping("/auth/sms/login")
    public Object login(@RequestBody Phone request) {
        codes.consume(request.phone(), "LOGIN", request.code());
        return auth.loginByPhone(request.phone(), request.role());
    }

    @GetMapping("/identity")
    public Profile profile(@RequestHeader(value="Authorization",required=false) String bearer) {
        return profile(auth.user(bearer).id());
    }

    private Profile profile(long id) {
        return db.query("SELECT phone,real_name,email,avatar_id,has_password FROM ride_identity WHERE user_id=?",
                (r,i) -> new Profile(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getBoolean(5)), id)
                .stream().findFirst().orElse(new Profile(null,null,null,null,true));
    }

    static void ensure(JdbcTemplate db, long id) {
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, id);
        if (db.queryForList("SELECT user_id FROM ride_identity WHERE user_id=?", id).isEmpty())
            db.update("INSERT INTO ride_identity(user_id) VALUES (?)", id);
    }

    @PostMapping("/identity/phone/send")
    public Object sendBinding(@RequestHeader(value="Authorization",required=false) String bearer, @RequestBody Phone request) {
        var user = auth.user(bearer);
        PhoneCodes.validate(request.phone());
        require(db.queryForList("SELECT user_id FROM ride_identity WHERE phone=?", request.phone()).isEmpty(),
                409, "手机号已绑定，请使用新的号码");
        codes.send(request.phone(), "BIND:" + user.id());
        return Map.of("retrySeconds",60);
    }

    @PutMapping("/identity/phone")
    @Transactional
    public Object bind(@RequestHeader(value="Authorization",required=false) String bearer, @RequestBody Phone request) {
        var user = auth.user(bearer);
        ensure(db, user.id());
        codes.consume(request.phone(), "BIND:" + user.id(), request.code());
        try {
            db.update("UPDATE ride_identity SET phone=? WHERE user_id=?", request.phone(), user.id());
        } catch (DuplicateKeyException ex) {
            throw new ApiError.Failure(409, "手机号已绑定，请使用新的号码");
        }
        inbox.send(user.id(), "账号安全", "已更新手机号，原登录会话已失效", null);
        auth.invalidate(user);
        return Map.of("changed",true);
    }

    @PutMapping("/identity/admin-contact")
    @Transactional
    public Profile contact(@RequestHeader(value="Authorization",required=false) String bearer, @Valid @RequestBody Contact request) {
        var admin = auth.user(bearer);
        AuthService.role(admin, "ADMIN");
        require(request.name().strip().matches("[\\p{L}· .'-]{2,40}") && request.name().matches(".*\\p{L}.*"),
                400, "姓名须为 2–40 位有效字符");
        ensure(db, admin.id());
        db.update("UPDATE ride_identity SET real_name=?,email=? WHERE user_id=?", request.name().strip(), request.email(), admin.id());
        inbox.send(admin.id(), "个人资料", "管理员联系方式已更新", null);
        return profile(admin.id());
    }

    @PutMapping("/identity/avatar")
    @Transactional
    public Profile avatar(@RequestHeader(value="Authorization",required=false) String bearer, @RequestBody Photo request) {
        var user = auth.user(bearer);
        ensure(db, user.id());
        String id = images.save(user.id(), "avatar", request.image());
        db.update("UPDATE ride_identity SET avatar_id=? WHERE user_id=?", id, user.id());
        inbox.send(user.id(), "个人资料", "头像已更新", null);
        return profile(user.id());
    }

    @GetMapping("/identity/{kind:avatars|documents}/{id}")
    public ResponseEntity<byte[]> image(@RequestHeader(value="Authorization",required=false) String bearer,
                                         @PathVariable String kind, @PathVariable String id) {
        var viewer = auth.user(bearer);
        byte[] data = images.get(id, viewer, kind.equals("avatars"));
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff").body(data);
    }

    public record Enable(@jakarta.validation.constraints.NotNull Boolean enabled) {}
    @PutMapping("/admin/passengers/{id}/access")
    @Transactional
    public Object access(@RequestHeader(value="Authorization",required=false) String bearer,
                         @PathVariable long id, @Valid @RequestBody Enable request) {
        AuthService.role(auth.user(bearer),"ADMIN");
        require(!db.queryForList("SELECT id FROM ride_users WHERE role='PASSENGER' AND id=? FOR UPDATE",id).isEmpty(),
                404, "乘客不存在");
        ensure(db,id);
        if (!request.enabled()) {
            // 使用当前读，避免 MySQL 可重复读事务漏掉等待用户锁期间刚提交的订单。
            require(db.queryForList("SELECT id FROM ride_orders WHERE passenger_id=? AND status NOT IN ('PAID','CANCELLED','REFUNDED') FOR UPDATE",id)
                    .isEmpty(),409,"乘客还有未处理订单");
            auth.invalidate(auth.find(id));
        }
        db.update("UPDATE ride_identity SET enabled=? WHERE user_id=?",request.enabled(),id);
        inbox.send(id,"账号安全",request.enabled() ? "账号已恢复" : "账号已停用",null);
        return Map.of("enabled",request.enabled());
    }
}
