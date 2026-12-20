package cn.npu.ride.integration;

import cn.npu.ride.ApiError;
import com.rh.common.api.ApiResponse;
import com.rh.common.error.ErrorCode;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 把 A/B/D 的轻量业务失败翻译为全系统统一响应体。 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class UnifiedFailureHandler {

    // 必填请求头缺失时 Spring 在进入业务方法前就抛出异常，保持与 AuthService 相同的登录提示。
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiResponse<Object>> missingHeader(MissingRequestHeaderException failure) {
        var code = "Authorization".equalsIgnoreCase(failure.getHeaderName())
                ? ErrorCode.UNAUTHENTICATED : ErrorCode.INVALID_PARAM;
        return ResponseEntity.status(code.httpStatus()).body(ApiResponse.fail(code));
    }

    @ExceptionHandler(ApiError.Failure.class)
    public ResponseEntity<ApiResponse<Object>> handle(ApiError.Failure failure) {
        ErrorCode code = switch (failure.status()) {
            case 400 -> ErrorCode.INVALID_PARAM;
            case 401 -> ErrorCode.UNAUTHENTICATED;
            case 403 -> ErrorCode.FORBIDDEN;
            case 404 -> ErrorCode.RESOURCE_NOT_FOUND;
            case 409 -> ErrorCode.ORDER_STATE_CONFLICT;
            case 422 -> ErrorCode.INVALID_PARAM;
            default -> failure.status() >= 500 ? ErrorCode.INTERNAL_ERROR : ErrorCode.INVALID_PARAM;
        };
        return ResponseEntity.status(failure.status())
                .body(ApiResponse.fail(code, failure.getMessage()));
    }
}
