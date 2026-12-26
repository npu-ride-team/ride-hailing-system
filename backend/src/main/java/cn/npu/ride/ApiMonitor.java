package cn.npu.ride;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.rh.web3.TraceIdFilter;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/** 仅聚合有限的业务分组。时间窗每秒一个桶，不保存 URL、查询参数、请求体或用户标识。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 12)
public class ApiMonitor extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(ApiMonitor.class);
    private static final int WINDOW = 300;
    private static final long SLOW_MS = 2000;
    private final Bucket[] window = new Bucket[WINDOW];
    private final Clock clock;
    private final MeterRegistry registry;

    public ApiMonitor(Clock clock, MeterRegistry registry) {
        this.clock = clock;
        this.registry = registry;
    }

    private static class Bucket {
        final long second;
        long requests, errors, denied, slow, totalMillis, maxMillis;
        Sample sample;

        Bucket(long second) {
            this.second = second;
        }
    }

    public record Sample(String domain, String requestId, int status, long durationMs, Instant at) {
    }

    public record Snapshot(int seconds, long requests, long errors, long denied, long slow, long meanMs, long maxMs,
        Sample latest) {
    }

    static String group(String uri) {
        return switch (uri.split("/", 4)[2]) {
            case "finance", "pricing", "bill" -> "finance";
            case "orders", "order", "order-history", "journeys" -> "orders";
            case "point", "address", "map", "dispatch", "route", "work-status" -> "mobility";
            case "identity", "auth", "driver", "admin" -> "accounts";
            default -> "other";
        };
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !path.startsWith("/api/") || path.equals("/api/health") || path.equals("/api/connect")
            || path.startsWith("/api/sse/") || path.equals("/api/operations/health");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws IOException, ServletException {
        long start = System.nanoTime();
        boolean finished = false;
        try {
            chain.doFilter(request, response);
            finished = true;
        } finally {
            if (!request.isAsyncStarted()) {
                int status = finished ? response.getStatus() : 500;
                record(group(request.getRequestURI()), status, System.nanoTime() - start,
                    response.getHeader(TraceIdFilter.REQUEST_HEADER));
            }
        }
    }

    void record(String group, int status, long nanos, String requestId) {
        long ms = TimeUnit.NANOSECONDS.toMillis(nanos);
        String outcome =
            status >= 500 ? "error" : status == 401 || status == 403 ? "denied" : status >= 400 ? "rejected" : "ok";
        Timer.builder("ride.api.duration").tags("domain", group, "outcome", outcome).register(registry).record(nanos,
            TimeUnit.NANOSECONDS);
        Instant now = clock.instant();
        long second = now.getEpochSecond();
        boolean warn = false;
        synchronized (window) {
            int slot = Math.floorMod(second, WINDOW);
            var b = window[slot];
            if (b == null || b.second != second) {
                b = window[slot] = new Bucket(second);
            }
            b.requests++;
            b.totalMillis += ms;
            b.maxMillis = Math.max(b.maxMillis, ms);
            if (status >= 500) {
                b.errors++;
            }
            if (status == 401 || status == 403) {
                b.denied++;
            }
            if (ms >= SLOW_MS) {
                b.slow++;
            }
            if (status >= 500 || ms >= SLOW_MS) {
                warn = b.sample == null;
                b.sample = new Sample(group, requestId, status, ms, now);
            }
        }
        if (warn) {
            LOG.warn("接口异常 domain={} status={} durationMs={} requestId={}", group, status, ms, requestId);
        }
    }

    public Snapshot snapshot() {
        long now = clock.instant().getEpochSecond();
        long total = 0, errors = 0, denied = 0, slow = 0, duration = 0, max = 0;
        Sample latest = null;
        synchronized (window) {
            for (var b : window) {
                if (b == null || b.second <= now - WINDOW || b.second > now) {
                    continue;
                }
                total += b.requests;
                duration += b.totalMillis;
                errors += b.errors;
                denied += b.denied;
                slow += b.slow;
                max = Math.max(max, b.maxMillis);
                if (b.sample != null && (latest == null || b.sample.at().isAfter(latest.at()))) {
                    latest = b.sample;
                }
            }
        }
        return new Snapshot(WINDOW, total, errors, denied, slow, total == 0 ? 0 : duration / total, max, latest);
    }
}
