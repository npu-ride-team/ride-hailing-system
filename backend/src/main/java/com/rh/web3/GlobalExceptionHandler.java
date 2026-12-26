package com.rh.web3;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.common.error.FieldViolation;

/**
 * 全局异常处理：把各类异常统一翻译为 {@link ApiResponse}，并保证 HTTP 状态与业务码自洽。
 *
 * <p>
 * 约定：{@code message} 可直接展示给用户；堆栈只进日志，不进响应体（service-catalog §9）。
 * </p>
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Object>> handleBiz(BizException ex) {
        ErrorCode code = ex.errorCode();
        if (code.httpStatus() >= 500) {
            LOG.error("业务异常(服务端) code={} message={}", code.code(), ex.getMessage(), ex);
        } else {
            LOG.info("业务异常 code={} message={}", code.code(), ex.getMessage());
        }
        ApiResponse<Object> body = ApiResponse.fail(code, ex.getMessage(), ex.data(), ex.details());
        return ResponseEntity.status(code.httpStatus()).body(body);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Object>> handleBeanValidation(MethodArgumentNotValidException ex) {
        List<FieldViolation> details = new ArrayList<>();
        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            details.add(new FieldViolation(fieldError.getField(), fieldError.getDefaultMessage()));
        }
        return ResponseEntity.badRequest()
            .body(ApiResponse.fail(ErrorCode.INVALID_PARAM, ErrorCode.INVALID_PARAM.defaultMessage(), null, details));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Object>> handleConstraint(ConstraintViolationException ex) {
        List<FieldViolation> details = new ArrayList<>();
        for (ConstraintViolation<?> violation : ex.getConstraintViolations()) {
            details.add(new FieldViolation(String.valueOf(violation.getPropertyPath()), violation.getMessage()));
        }
        return ResponseEntity.badRequest()
            .body(ApiResponse.fail(ErrorCode.INVALID_PARAM, ErrorCode.INVALID_PARAM.defaultMessage(), null, details));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MissingServletRequestParameterException.class,
        MethodArgumentTypeMismatchException.class, HttpRequestMethodNotSupportedException.class})
    public ResponseEntity<ApiResponse<Object>> handleBadRequest(Exception ex) {
        LOG.info("请求格式错误: {}", ex.getMessage());
        return ResponseEntity.badRequest().body(ApiResponse.fail(ErrorCode.INVALID_PARAM));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Object>> handleNotFound(NoResourceFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.fail(ErrorCode.RESOURCE_NOT_FOUND));
    }

    // 页面切换或刷新会断开 SSE。此时响应流已经不可写，不能再往其中写入 JSON 错误体。
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleClosedStream(AsyncRequestNotUsableException ex) {
        LOG.debug("异步响应已关闭", ex);
    }

    // 容器也可能直接报告 IOException。已提交的响应不能再改成 JSON。
    @ExceptionHandler(IOException.class)
    public ResponseEntity<ApiResponse<Object>> handleIo(IOException ex, HttpServletResponse response) {
        if (!response.isCommitted()) {
            return handleUnexpected(ex);
        }
        String contentType = response.getContentType();
        if (contentType != null && contentType.startsWith(MediaType.TEXT_EVENT_STREAM_VALUE)) {
            LOG.debug("SSE 连接已断开", ex);
        } else {
            LOG.warn("响应发送中断", ex);
        }
        return null;
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Object>> handleUnexpected(Exception ex) {
        LOG.error("未预期异常", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(ApiResponse.fail(ErrorCode.INTERNAL_ERROR));
    }
}
