package com.rh.common.api;

import com.rh.common.error.ErrorCode;
import com.rh.common.error.FieldViolation;
import com.rh.common.time.Times;
import com.rh.common.trace.TraceContext;

import java.util.List;

/**
 * 统一响应体（service-catalog §4.3）：
 *
 * <pre>{@code
 * {
 *   "code": "0",
 *   "message": "ok",
 *   "data": {},
 *   "traceId": "9f2c1e7ab34d4c1f",
 *   "requestId": "01HQ8Z6K3M9V2T",
 *   "timestamp": "2026-11-29T10:15:52+08:00"
 * }
 * }</pre>
 *
 * <ul>
 *   <li>{@code code}：字符串业务码，{@code "0"} 表示成功；失败为 {@code DOMAIN_REASON}；</li>
 *   <li>{@code message}：可直接展示给用户的中文；</li>
 *   <li>{@code data}：失败时为 {@code null}；分页固定为 {@link PageResult}；</li>
 *   <li>{@code details}：字段级校验错误，成功时为 {@code null}。</li>
 * </ul>
 */
public record ApiResponse<T>(
        String code,
        String message,
        T data,
        String traceId,
        String requestId,
        String timestamp,
        List<FieldViolation> details) {

    public static final String SUCCESS = "0";

    private static String nowIso() {
        return Times.rfc3339(Times.now());
    }

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(SUCCESS, "ok", data,
                TraceContext.traceId(), TraceContext.requestId(), nowIso(), null);
    }

    public static ApiResponse<Void> ok() {
        return ok(null);
    }

    public static <T> ApiResponse<T> fail(ErrorCode errorCode) {
        return fail(errorCode, errorCode.defaultMessage(), null, null);
    }

    public static <T> ApiResponse<T> fail(ErrorCode errorCode, String message) {
        return fail(errorCode, message, null, null);
    }

    public static <T> ApiResponse<T> fail(ErrorCode errorCode, String message, T data,
                                          List<FieldViolation> details) {
        return new ApiResponse<>(errorCode.code(), message, data,
                TraceContext.traceId(), TraceContext.requestId(), nowIso(), details);
    }

    public boolean success() {
        return SUCCESS.equals(code);
    }
}
