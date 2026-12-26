package cn.npu.pricing;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

@Component
class PricingAccessLog extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(PricingAccessLog.class);
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9_.:-]{1,80}");
    private final LongAdder quoteRequests = new LongAdder();
    private final LongAdder quoteMicros = new LongAdder();
    private final LongAdder errors = new LongAdder();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String supplied = request.getHeader("X-Request-Id");
        String id = supplied != null && SAFE_ID.matcher(supplied).matches() ? supplied : UUID.randomUUID().toString();
        response.setHeader("X-Request-Id", id);
        long started = System.nanoTime();
        String previous = MDC.get("requestId");
        MDC.put("requestId", id);
        try {
            chain.doFilter(request, response);
        } finally {
            long elapsed = TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - started);
            Object matched = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            String route = matched == null ? "unmatched" : matched.toString();
            if ("/api/pricing/quotes".equals(route)) {
                quoteRequests.increment();
                quoteMicros.add(elapsed);
            }
            if (response.getStatus() >= 500) {
                errors.increment();
            }
            LOG.info("service=pricing requestId={} method={} route={} status={} elapsedMicros={}", id,
                request.getMethod(), route, response.getStatus(), elapsed);
            if (previous == null) {
                MDC.remove("requestId");
            } else {
                MDC.put("requestId", previous);
            }
        }
    }

    Map<String, Long> counters() {
        return Map.of("quoteRequests", quoteRequests.sum(), "quoteTotalMicros", quoteMicros.sum(), "serverErrors",
            errors.sum());
    }
}
