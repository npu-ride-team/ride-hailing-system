package com.rh.web3;

import com.rh.common.id.Ulid;
import com.rh.common.trace.TraceContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 注入全链路追踪标识（service-catalog §4.8）。
 *
 * <ul>
 *   <li>{@code X-Trace-Id}：32 位 hex，上游有则透传，无则生成；</li>
 *   <li>{@code requestId}：ULID，每次请求唯一，便于用户报障时定位；</li>
 *   <li>两者写入 MDC 与 {@link TraceContext}，并回传 {@code X-Trace-Id} 响应头。</li>
 * </ul>
 */
public class TraceIdFilter extends OncePerRequestFilter {

    public static final String TRACE_HEADER = "X-Trace-Id";
    public static final String REQUEST_HEADER = "X-Request-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String traceId = request.getHeader(TRACE_HEADER);
        if (traceId == null || !traceId.matches("[a-fA-F0-9]{32}")) {
            traceId = randomHex32();
        }
        String requestId = Ulid.newId();
        if (request.getRequestURI().startsWith("/api/")) {
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("X-Content-Type-Options", "nosniff");
        }

        TraceContext.set(traceId, requestId);
        MDC.put("traceId", traceId);
        MDC.put("requestId", requestId);
        response.setHeader(TRACE_HEADER, traceId);
        response.setHeader(REQUEST_HEADER, requestId);

        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove("traceId");
            MDC.remove("requestId");
            TraceContext.clear();
        }
    }

    private static String randomHex32() {
        long hi = ThreadLocalRandom.current().nextLong();
        long lo = ThreadLocalRandom.current().nextLong();
        return String.format("%016x%016x", hi, lo);
    }
}
