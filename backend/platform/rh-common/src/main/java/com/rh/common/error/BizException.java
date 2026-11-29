package com.rh.common.error;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 业务异常。由各服务的全局异常处理器翻译为统一响应体。
 *
 * <p>{@code data} 用于携带客户端需要的上下文，例如 409 冲突时的
 * {@code currentStatus} / {@code currentVersion}，或 422 时建议的下一步。</p>
 */
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;
    private final transient Map<String, Object> data;
    private final transient List<FieldViolation> details;

    public BizException(ErrorCode errorCode) {
        this(errorCode, errorCode.defaultMessage(), null, null);
    }

    public BizException(ErrorCode errorCode, String message) {
        this(errorCode, message, null, null);
    }

    public BizException(ErrorCode errorCode, String message, Map<String, Object> data,
                        List<FieldViolation> details) {
        super(message == null ? errorCode.defaultMessage() : message);
        this.errorCode = errorCode;
        this.data = data == null ? null : new LinkedHashMap<>(data);
        this.details = details;
    }

    public static BizException of(ErrorCode errorCode, String message) {
        return new BizException(errorCode, message);
    }

    /** 带上下文数据的异常，如 {@code VERSION_CONFLICT} 附带当前状态与版本。 */
    public static BizException withData(ErrorCode errorCode, String message, Map<String, Object> data) {
        return new BizException(errorCode, message, data, null);
    }

    public static BizException ofField(ErrorCode errorCode, String field, String message) {
        return new BizException(errorCode, errorCode.defaultMessage(), null,
                List.of(new FieldViolation(field, message)));
    }

    public ErrorCode errorCode() {
        return errorCode;
    }

    public Map<String, Object> data() {
        return data;
    }

    public List<FieldViolation> details() {
        return details;
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
        // 业务异常是"预期分支"，不采集堆栈，降低高频路径开销
        return this;
    }
}
