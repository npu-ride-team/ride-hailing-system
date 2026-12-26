package cn.npu.ride;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.npu.ride.ApiError.require;

@RestController
@RequestMapping("/api/personal/email")
public class PersonalEmail {
    private final AuthService auth;
    private final JdbcTemplate db;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<Long, Challenge> pending = new ConcurrentHashMap<>();
    @Value("${RIDE_SMTP_HOST:}")
    private String host;
    @Value("${RIDE_SMTP_USER:}")
    private String sender;
    @Value("${RIDE_SMTP_PASSWORD:}")
    private String password;
    @Value("${RIDE_SMTP_PORT:465}")
    private int port;

    public PersonalEmail(AuthService auth, JdbcTemplate db, Clock clock) {
        this.auth = auth;
        this.db = db;
        this.clock = clock;
    }

    private record Challenge(String email, String code, Instant issued, int attempts) {
    }

    public record Address(@NotBlank @Email @Size(max = 120) String email, String code) {
    }

    private long owner(String token) {
        var u = auth.user(token);
        require(!"ADMIN".equals(u.role()), 403, "管理员请使用联系方式设置");
        return u.id();
    }

    @GetMapping
    public Object status(@RequestHeader("Authorization") String token) {
        owner(token);
        return Map.of("ready", ready());
    }

    private boolean ready() {
        return !host.isBlank() && !sender.isBlank() && !password.isBlank();
    }

    @PostMapping
    public Object send(@RequestHeader("Authorization") String token, @RequestBody @Valid Address a) {
        long id = owner(token);
        require(ready(), 503, "尚未配置发信邮箱");
        var now = clock.instant();
        pending.values().removeIf(c -> !now.isBefore(c.issued.plusSeconds(300)));
        var challenge = new Challenge(a.email(), String.format(Locale.ROOT, "%06d", random.nextInt(1000000)), now, 0);
        pending.compute(id, (key, old) -> {
            require(old == null || !now.isBefore(old.issued.plusSeconds(60)), 429, "请稍后再试");
            return challenge;
        });
        try {
            var props = new Properties();
            props.setProperty("mail.smtp.ssl.enable", "true");
            props.setProperty("mail.smtp.ssl.checkserveridentity", "true");
            for (String key : List.of("connectiontimeout", "timeout", "writetimeout")) {
                props.setProperty("mail.smtp." + key, "5000");
            }
            var session = Session.getInstance(props);
            var message = new MimeMessage(session);
            message.setFrom(new InternetAddress(sender, true));
            message.setRecipient(Message.RecipientType.TO, new InternetAddress(a.email(), true));
            message.setSubject("行间邮箱验证", "UTF-8");
            message.setText("你的验证码为 " + challenge.code + "，5 分钟内有效。请勿转发。", "UTF-8");
            try (var transport = session.getTransport("smtp")) {
                transport.connect(host, port, sender, password);
                transport.sendMessage(message, message.getAllRecipients());
            }
        } catch (MessagingException ex) {
            pending.remove(id, challenge);
            throw new ApiError.Failure(503, "邮件未能发送，请稍后重试");
        }
        return Map.of("sent", true);
    }

    @PutMapping
    @Transactional
    public Object verify(@RequestHeader("Authorization") String token, @RequestBody @Valid Address a) {
        long id = owner(token);
        var accepted = new java.util.concurrent.atomic.AtomicBoolean();
        pending.computeIfPresent(id, (key, c) -> {
            if (!clock.instant().isBefore(c.issued.plusSeconds(300)) || c.attempts >= 5) {
                return c;
            }
            if (c.email.equals(a.email()) && c.code.equals(a.code())) {
                accepted.set(true);
                return new Challenge(c.email, "", c.issued, 5);
            }
            return new Challenge(c.email, c.code, c.issued, c.attempts + 1);
        });
        require(accepted.get(), 400, "验证码无效或已过期");
        IdentityController.ensure(db, id);
        db.update("UPDATE ride_identity SET email=? WHERE user_id=?", a.email(), id);
        return Map.of("saved", true);
    }
}
