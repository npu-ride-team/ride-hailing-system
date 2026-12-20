package com.rh.dispatch.domain.port;

import java.util.Optional;

/** 订单（IF-07/08）。提供方：A 的 order-service。 */
public interface OrderPort {

    /** 司机当前进行中的订单；无则空。 */
    Optional<OrderBrief> findCurrentByDriver(String driverId);

    Optional<OrderBrief> findById(String orderId);

    /** IF-07：自动重派耗尽时记录事实，订单保留 WAITING，仍可由乘客重新匹配。 */
    void recordNoDriverAvailable(String orderId);

    /**
     * 接单。
     *
     * @param expectedVersion 前端拿到的订单版本，用于乐观并发
     * @param idempotencyKey  同一司机同一次点击的重试键
     */
    AcceptResult accept(String orderId, String driverId, long expectedVersion, String idempotencyKey);
}
