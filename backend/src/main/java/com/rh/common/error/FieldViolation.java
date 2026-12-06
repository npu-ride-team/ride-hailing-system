package com.rh.common.error;

/**
 * 字段级校验错误，对应统一响应体的 {@code details} 数组：
 * {@code [{"field":"phone","message":"手机号格式不正确"}]}。
 */
public record FieldViolation(String field, String message) {
}
