package com.rh.common.trace;

/**
 * 请求追踪上下文。
 *
 * <p>本模块不依赖 SLF4J 的 MDC，避免把日志实现带进使用方；由各服务的 TraceFilter 在
 * 请求进入时 {@link #set(String, String)}、结束时 {@link #clear()}，业务代码只读。</p>
 */
public final class TraceContext {

    private static final ThreadLocal<String> TRACE_ID = new ThreadLocal<>();
    private static final ThreadLocal<String> REQUEST_ID = new ThreadLocal<>();

    private TraceContext() {
    }

    public static void set(String traceId, String requestId) {
        TRACE_ID.set(traceId);
        REQUEST_ID.set(requestId);
    }

    public static String traceId() {
        return TRACE_ID.get();
    }

    public static String requestId() {
        return REQUEST_ID.get();
    }

    public static void clear() {
        TRACE_ID.remove();
        REQUEST_ID.remove();
    }
}
