package cn.npu.ride;

import java.util.Map;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DriverPresenceController {
    private final AuthService auth;
    private final DriverPresence presence;

    public DriverPresenceController(AuthService auth, DriverPresence presence) {
        this.auth = auth;
        this.presence = presence;
    }

    @PostMapping("/api/driver/heartbeat")
    public Map<String, Boolean> heartbeat(@RequestHeader("Authorization") String token) {
        var user = auth.user(token);
        AuthService.role(user, "DRIVER");
        if (user.online()) {
            presence.heartbeat(Long.toString(user.id()));
        }
        return Map.of("online", user.online());
    }
}
