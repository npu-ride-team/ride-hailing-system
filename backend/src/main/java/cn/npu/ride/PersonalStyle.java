package cn.npu.ride;

import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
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
public class PersonalStyle {
    private final AuthService auth;
    private final JdbcTemplate db;

    public PersonalStyle(AuthService auth, JdbcTemplate db) {
        this.auth = auth;
        this.db = db;
    }

    public record Style(@NotNull @Pattern(regexp = "city|night|tower|palace|mountain") String theme,
        @NotNull @Pattern(regexp = "red|jade|blue|purple|honey") String outfit,
        @NotNull @Pattern(regexp = "court|flower|party|crown|none") String hat, boolean motion,
        @NotNull @Pattern(regexp = "small|medium|large") String size,
        @NotNull @Pattern(regexp = "off|daily|normal") String hints,
        @NotNull @Pattern(regexp = "|first|ten|hundred|far|cities|year|night|century|rated|master") String medal) {
    }

    @GetMapping("/style")
    public Style get(@RequestHeader("Authorization") String token) {
        return db
            .query("SELECT theme,outfit,hat,motion,size_mode,hints,medal FROM ride_style WHERE user_id=?",
                (r, i) -> new Style(r.getString(1), r.getString(2), r.getString(3), r.getBoolean(4), r.getString(5),
                    r.getString(6), r.getString(7)),
                auth.user(token).id())
            .stream().findFirst().orElse(new Style("city", "red", "court", true, "medium", "normal", ""));
    }

    @PutMapping("/style")
    @Transactional
    public Style save(@RequestHeader("Authorization") String token, @RequestBody @Valid Style style) {
        long id = auth.user(token).id();
        db.queryForObject("SELECT id FROM ride_users WHERE id=? FOR UPDATE", Long.class, id);
        db.update("DELETE FROM ride_style WHERE user_id=?", id);
        db.update(
            "INSERT INTO ride_style(user_id,theme,outfit,hat,motion,size_mode,hints,medal) VALUES (?,?,?,?,?,?,?,?)",
            id, style.theme(), style.outfit(), style.hat(), style.motion(), style.size(), style.hints(), style.medal());
        return style;
    }

    @PutMapping("/orders/{id}/simulation")
    @Transactional
    public Object mark(@RequestHeader("Authorization") String token, @PathVariable long id) {
        var driver = auth.user(token);
        AuthService.role(driver, "DRIVER");
        require(!db
            .queryForList("SELECT id FROM ride_orders WHERE id=? AND driver_id=? AND status='IN_PROGRESS' FOR UPDATE",
                id, driver.id())
            .isEmpty(), 404, "找不到进行中的行程");
        if (db.queryForList("SELECT order_id FROM ride_simulations WHERE order_id=?", id).isEmpty()) {
            db.update("INSERT INTO ride_simulations(order_id) VALUES (?)", id);
        }
        return Map.of("marked", true);
    }
}
