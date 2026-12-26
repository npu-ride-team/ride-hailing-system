package cn.npu.ride;

import java.util.Map;
import java.util.ResourceBundle;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import cn.npu.ride.IdentityController.Contact;
import cn.npu.ride.IdentityController.Enable;
import cn.npu.ride.IdentityController.Phone;
import cn.npu.ride.IdentityController.Photo;
import cn.npu.ride.IdentityController.Profile;

import static cn.npu.ride.ApiError.require;

/** Identity profile operations shared by the existing HTTP contract. */
@Service
public class IdentityProfileService {
    private static final ResourceBundle MESSAGES = ResourceBundle.getBundle("b-identity-messages");
    private final AuthService auth;
    private final JdbcTemplate db;
    private final PhoneCodes codes;
    private final IdentityImages images;
    private final Inbox inbox;

    public IdentityProfileService(AuthService auth, JdbcTemplate db, PhoneCodes codes, IdentityImages images,
        Inbox inbox) {
        this.auth = auth;
        this.db = db;
        this.codes = codes;
        this.images = images;
        this.inbox = inbox;
    }

    public Profile profile(String bearer) {
        return profile(auth.user(bearer).id());
    }

    private Profile profile(long id) {
        return db.query("SELECT phone,real_name,email,avatar_id,has_password FROM ride_identity WHERE user_id=?",
            (r, i) -> new Profile(r.getString(1), r.getString(2), r.getString(3), r.getString(4), r.getBoolean(5)), id)
            .stream().findFirst().orElse(new Profile(null, null, null, null, true));
    }

    static void ensure(JdbcTemplate db, long id) {
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, id);
        if (db.queryForList("SELECT user_id FROM ride_identity WHERE user_id=?", id).isEmpty()) {
            db.update("INSERT INTO ride_identity(user_id) VALUES (?)", id);
        }
    }

    public Object sendBinding(String bearer, Phone request) {
        var user = auth.user(bearer);
        PhoneCodes.validate(request.phone());
        require(db.queryForList("SELECT user_id FROM ride_identity WHERE phone=?", request.phone()).isEmpty(), 409,
            message("phone.alreadyBound"));
        codes.send(request.phone(), "BIND:" + user.id());
        return Map.of("retrySeconds", 60);
    }

    @Transactional
    public Object bind(String bearer, Phone request) {
        var user = auth.user(bearer);
        ensure(db, user.id());
        codes.consume(request.phone(), "BIND:" + user.id(), request.code());
        try {
            db.update("UPDATE ride_identity SET phone=? WHERE user_id=?", request.phone(), user.id());
        } catch (DuplicateKeyException ex) {
            throw new ApiError.Failure(409, message("phone.alreadyBound"));
        }
        inbox.send(user.id(), message("topic.accountSecurity"), message("phone.changed"), null);
        auth.invalidate(user);
        return Map.of("changed", true);
    }

    @Transactional
    public Profile contact(String bearer, Contact request) {
        var admin = auth.user(bearer);
        AuthService.role(admin, "ADMIN");
        require(request.name().strip().matches("[\\p{L}· .'-]{2,40}") && request.name().matches(".*\\p{L}.*"), 400,
            message("contact.invalidName"));
        ensure(db, admin.id());
        db.update("UPDATE ride_identity SET real_name=?,email=? WHERE user_id=?", request.name().strip(),
            request.email(), admin.id());
        inbox.send(admin.id(), message("topic.profile"), message("contact.updated"), null);
        return profile(admin.id());
    }

    // Read the committed profile after waiting for a concurrent upload, including on a no-op retry.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Profile avatar(String bearer, Photo request) {
        var user = auth.user(bearer);
        ensure(db, user.id());
        images.saveChangedAvatar(user.id(), request.image()).ifPresent(id -> {
            db.update("UPDATE ride_identity SET avatar_id=? WHERE user_id=?", id, user.id());
            inbox.send(user.id(), message("topic.profile"), message("avatar.updated"), null);
        });
        return profile(user.id());
    }

    @Transactional
    public Object access(String bearer, long id, Enable request) {
        AuthService.role(auth.user(bearer), "ADMIN");
        require(!db.queryForList("SELECT id FROM ride_users WHERE role='PASSENGER' AND id=? FOR UPDATE", id).isEmpty(),
            404, message("passenger.notFound"));
        ensure(db, id);
        if (!request.enabled()) {
            // Use a current read to include orders committed while waiting for the user lock.
            require(db.queryForList(
                "SELECT id FROM ride_orders WHERE passenger_id=? AND status NOT IN ('PAID','CANCELLED','REFUNDED') FOR UPDATE",
                id).isEmpty(), 409, message("passenger.pendingOrders"));
            auth.invalidate(auth.find(id));
        }
        db.update("UPDATE ride_identity SET enabled=? WHERE user_id=?", request.enabled(), id);
        inbox.send(id, message("topic.accountSecurity"),
            request.enabled() ? message("access.restored") : message("access.disabled"), null);
        return Map.of("enabled", request.enabled());
    }

    private static String message(String key) {
        return MESSAGES.getString(key);
    }
}
