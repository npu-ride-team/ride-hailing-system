package cn.npu.ride;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import static cn.npu.ride.ApiError.require;

/** 单实例的短时验证码。换绑码同时绑定用户和用途，登录码不能用于换绑。 */
@Component
public class PhoneCodes {
    @FunctionalInterface
    interface Sender {
        void send(String phone, String code);
    }

    private record Challenge(String scope, String code, Instant sent, int failures) {
    }

    private final Map<String, Challenge> pending = new HashMap<>();
    private final SecureRandom rng = new SecureRandom();
    private final Clock clock;
    private final Sender sender;
    private Instant window = Instant.EPOCH;
    private int count;

    @Autowired
    public PhoneCodes(@Value("${RIDE_SMS_URL:}") String endpoint, @Value("${RIDE_SMS_TOKEN:}") String token,
        @Value("${RIDE_SMS_CONSOLE:false}") boolean interactive) {
        this(Clock.systemUTC(), (phone, code) -> {
            if (endpoint.isBlank() && interactive && System.console() != null) {
                System.console().printf("仅限测试，尾号 %s 的验证码 %s，5 分钟有效%n", phone.substring(7), code);
                return;
            }
            require(endpoint.startsWith("https://") && !token.isBlank(), 503, "短信服务尚未配置，请用账号密码登录或联系主机。");
            var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(3000);
            factory.setReadTimeout(5000);
            try {
                RestClient.builder().requestFactory(factory).build().post().uri(endpoint)
                    .headers(h -> h.setBearerAuth(token)).body(Map.of("phone", phone, "code", code, "ttlSeconds", 300))
                    .exchange((req, res) -> {
                        require(res.getStatusCode().is2xxSuccessful(), 503, "短信发送失败，请稍后再试");
                        return true;
                    });
            } catch (RuntimeException e) {
                throw new ApiError.Failure(503, "短信发送失败，请稍后再试");
            }
        });
    }

    PhoneCodes(Clock clock, Sender sender) {
        this.clock = clock;
        this.sender = sender;
    }

    static void validate(String phone) {
        require(phone != null && phone.matches("1[0-9]{10}"), 400, "请输入 11 位手机号");
    }

    public void send(String phone, String scope) {
        validate(phone);
        Challenge challenge;
        synchronized (pending) {
            Instant now = clock.instant();
            pending.values().removeIf(c -> !now.isBefore(c.sent.plusSeconds(300)));
            if (!now.isBefore(window.plusSeconds(60))) {
                window = now;
                count = 0;
            }
            Challenge old = pending.get(phone);
            require(old == null || Duration.between(old.sent, now).toSeconds() >= 60, 429, "验证码已发送，请稍候再试");
            require(count < 30, 429, "当前请求过多，请稍后再试");
            count++;
            challenge = new Challenge(scope, Integer.toString(100000 + rng.nextInt(900000)), now, 0);
            pending.put(phone, challenge);
        }
        try {
            sender.send(phone, challenge.code);
        } catch (RuntimeException ex) {
            synchronized (pending) {
                pending.remove(phone, challenge);
            }
            throw ex;
        }
    }

    public void consume(String phone, String scope, String code) {
        validate(phone);
        require(code != null && code.matches("[0-9]{6}"), 400, "请输入 6 位数字验证码");
        synchronized (pending) {
            Challenge c = pending.get(phone);
            require(c != null && c.scope.equals(scope) && clock.instant().isBefore(c.sent.plusSeconds(300)), 400,
                "验证码已过期或未发送，请重新获取");
            require(c.failures < 5, 429, "错误次数已达上限，请重新获取验证码");
            if (!c.code.equals(code)) {
                pending.put(phone, new Challenge(scope, c.code, c.sent, c.failures + 1));
                throw new ApiError.Failure(400, "验证码不正确");
            }
            // 已消费也保留剩余冷却时间，防止连续发送。
            pending.put(phone, new Challenge("", "", c.sent, 5));
        }
    }
}
