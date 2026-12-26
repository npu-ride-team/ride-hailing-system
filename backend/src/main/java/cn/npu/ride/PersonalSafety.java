package cn.npu.ride;

import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.ride.ApiError.require;

@RestController
@RequestMapping("/api/personal")
public class PersonalSafety {
    private final AuthService auth;
    private final JdbcTemplate db;

    public PersonalSafety(AuthService auth, JdbcTemplate db) {
        this.auth = auth;
        this.db = db;
    }

    public record Privacy(boolean visibleAvatar, boolean banners, boolean personalized, boolean greetings) {
    }

    public record Contact(Long id, @NotBlank @Size(max = 30) String name,
        @NotBlank @Pattern(regexp = "1[0-9]{10}") String phone) {
    }

    @GetMapping("/privacy")
    public Privacy privacy(@RequestHeader("Authorization") String token) {
        return db.query("SELECT visible_avatar,banners,personalized,greetings FROM ride_privacy WHERE user_id=?",
            (r, i) -> new Privacy(r.getBoolean(1), r.getBoolean(2), r.getBoolean(3), r.getBoolean(4)),
            auth.user(token).id()).stream().findFirst().orElse(new Privacy(true, true, false, false));
    }

    @PutMapping("/privacy")
    @Transactional
    public Privacy privacy(@RequestHeader("Authorization") String token, @RequestBody Privacy value) {
        long id = auth.user(token).id();
        lock(id);
        db.update("DELETE FROM ride_privacy WHERE user_id=?", id);
        db.update("INSERT INTO ride_privacy(user_id,visible_avatar,banners,personalized,greetings) VALUES (?,?,?,?,?)",
            id, value.visibleAvatar(), value.banners(), value.personalized(), value.greetings());
        return value;
    }

    private void lock(long id) {
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, id);
    }

    @GetMapping("/devices")
    public Object devices(@RequestHeader("Authorization") String token) {
        return Map.of("sessions", auth.devices(token), "history",
            db.queryForList("SELECT device,logged_at FROM ride_login_events WHERE user_id=? ORDER BY id DESC LIMIT 10",
                auth.user(token).id()));
    }

    @DeleteMapping("/devices/others")
    public Object leave(@RequestHeader("Authorization") String token) {
        auth.logoutOthers(token);
        return Map.of("done", true);
    }

    @GetMapping("/contacts")
    public Object contacts(@RequestHeader("Authorization") String token) {
        return db.queryForList("SELECT id,contact_name,phone FROM ride_contacts WHERE user_id=? ORDER BY id",
            auth.user(token).id());
    }

    @PutMapping("/contacts")
    @Transactional
    public Object save(@RequestHeader("Authorization") String token, @Valid @RequestBody Contact contact) {
        long id = auth.user(token).id();
        lock(id);
        var ids = db.queryForList("SELECT id FROM ride_contacts WHERE user_id=? AND phone=?", Long.class, id,
            contact.phone());
        require(ids.isEmpty() || ids.getFirst().equals(contact.id()), 409, "该号码已保存");
        if (contact.id() == null) {
            require(db.queryForObject("SELECT COUNT(*) FROM ride_contacts WHERE user_id=?", Long.class, id) < 3, 409,
                "最多添加三位紧急联系人");
            db.update("INSERT INTO ride_contacts(user_id,contact_name,phone) VALUES (?,?,?)", id,
                contact.name().strip(), contact.phone());
        } else {
            require(db.update("UPDATE ride_contacts SET contact_name=?,phone=? WHERE user_id=? AND id=?",
                contact.name().strip(), contact.phone(), id, contact.id()) == 1, 404, "找不到联系人");
        }
        return Map.of("saved", true);
    }

    @DeleteMapping("/contacts/{id}")
    public Object remove(@RequestHeader("Authorization") String token, @PathVariable long id) {
        require(db.update("DELETE FROM ride_contacts WHERE user_id=? AND id=?", auth.user(token).id(), id) == 1, 404,
            "找不到联系人");
        return Map.of("deleted", true);
    }
}
