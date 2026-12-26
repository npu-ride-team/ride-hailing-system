package cn.npu.payment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.Map;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnProperty(name = "funds.external-jobs", havingValue = "true")
class LabJobs {
    private final DataSource source;
    private final byte[] token;
    private final Map<String, Runnable> jobs;

    LabJobs(DataSource source, @Value("${internal.token}") String token, Outbox outbox, ReconcileJob reconciliation,
        ChannelFollowup channels) {
        this.source = source;
        if (token.isBlank()) {
            throw new IllegalArgumentException("D_INTERNAL_TOKEN is required");
        }
        this.token = token.getBytes(StandardCharsets.UTF_8);
        jobs = Map.of("reconcile", reconciliation::inspect, "followup", channels::poll, "retry", outbox::deliver);
    }

    @PostMapping("/internal/jobs/{name}")
    Map<String, Boolean> run(@PathVariable String name,
        @RequestHeader(value = "X-Internal-Token", defaultValue = "") String provided) throws SQLException {
        Store.require(MessageDigest.isEqual(token, provided.getBytes(StandardCharsets.UTF_8)), HttpStatus.FORBIDDEN,
            "无任务权限");
        var task = jobs.get(name);
        if (task == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        // Hold one MySQL session for the lock. Business operations keep their own short transactions.
        try (var session = source.getConnection(); var acquire = session.prepareStatement("SELECT GET_LOCK(?,0)");
            var release = session.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            String key = "ride-d-" + Integer.toUnsignedString(session.getCatalog().hashCode()) + "-" + name;
            acquire.setString(1, key);
            release.setString(1, key);
            try (var result = acquire.executeQuery()) {
                if (!result.next() || result.getObject(1) == null) {
                    throw new SQLException("Job lock unavailable");
                }
                if (result.getInt(1) == 0) {
                    return Map.of("executed", false);
                }
            }
            try {
                task.run();
                return Map.of("executed", true);
            } finally {
                release.execute();
            }
        }
    }
}
