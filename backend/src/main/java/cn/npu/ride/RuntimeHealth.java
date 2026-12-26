package cn.npu.ride;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.rh.common.cache.RedisGate;

@RestController
public class RuntimeHealth {
    private static final Logger LOG = LoggerFactory.getLogger(RuntimeHealth.class);
    private final ApiMonitor monitor;
    private final RedisGate redis;
    private final AuthService auth;
    private final Inbox inbox;
    private final boolean redisExpected;
    private List<String> active = List.of();

    public RuntimeHealth(ApiMonitor monitor, RedisGate redis, AuthService auth, Inbox inbox,
        @Value("${ride.quality.redis-required:false}") boolean redisExpected) {
        this.monitor = monitor;
        this.redis = redis;
        this.auth = auth;
        this.inbox = inbox;
        this.redisExpected = redisExpected;
    }

    public record Report(ApiMonitor.Snapshot api, RedisGate.Snapshot cache, List<String> alerts) {
    }

    @GetMapping("/api/operations/health")
    public Report health(@RequestHeader("Authorization") String token) {
        AuthService.role(auth.user(token), "ADMIN");
        return report();
    }

    Report report() {
        var api = monitor.snapshot();
        var cache = redis.snapshot();
        var alerts = new ArrayList<String>();
        if (api.errors() >= 3) {
            alerts.add("5 分钟内至少 3 次服务错误");
        }
        if (api.slow() >= 5) {
            alerts.add("5 分钟内至少 5 次请求耗时达到 2 秒");
        }
        if (redisExpected && ("OPEN".equals(cache.status()) || "HALF_OPEN".equals(cache.status()))) {
            alerts.add("Redis 异常，地图和调度正在使用降级路径");
        }
        return new Report(api, cache, List.copyOf(alerts));
    }

    // 单进程状态按变化通知。先写入站内消息再更新状态，发送失败时下一轮重试。
    @Scheduled(initialDelayString = "${ride.quality.check-ms:30000}",
        fixedDelayString = "${ride.quality.check-ms:30000}")
    public synchronized void check() {
        var current = report();
        if (active.equals(current.alerts())) {
            return;
        }
        String title = current.alerts().isEmpty() ? "运行恢复" : "运行告警";
        String body = current.alerts().isEmpty() ? "当前已低于告警阈值" : String.join("。", current.alerts());
        var sample = current.api().latest();
        if (sample != null && !current.alerts().isEmpty()) {
            body += "。最近异常请求 " + sample.requestId();
        }
        inbox.admins(title, body, null);
        active = current.alerts();
        LOG.info("{} {}", title, body);
    }
}
