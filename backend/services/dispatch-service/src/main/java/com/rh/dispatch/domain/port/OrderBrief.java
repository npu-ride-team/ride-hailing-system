package com.rh.dispatch.domain.port;

import java.math.BigDecimal;

/**
 * 订单摘要（IF-07/08 只读侧）。字段与 order-service 契约一致。
 *
 * <p>订单状态沿用教师 1—9 整数，C <b>不翻译数字含义</b>，只用 {@code status} 做流程分支，
 * 展示用 {@code statusName}。</p>
 */
public record OrderBrief(
        String orderId,
        int status,
        String statusCode,
        String statusName,
        long version,
        String passengerId,
        String driverId,
        String cityCode,
        String originAddress,
        String destAddress,
        BigDecimal originLng,
        BigDecimal originLat,
        BigDecimal destLng,
        BigDecimal destLat,
        Long estimatedAmountFen) {
}
