package com.rh.dispatch.domain.port;

import java.util.Optional;

/** 订单（IF-07/08）。提供方：A 的 order-service。 */
public interface OrderPort {

    /** 司机当前进行中的订单；无则空。 */
    Optional<OrderBrief> findCurrentByDriver(String driverId);

    Optional<OrderBrief> findById(String orderId);

    /** 同一事务中按订单、派单任务的顺序锁定，避免取消和重派互相覆盖。 */
    void lockForDispatch(String orderId);

    /**
     * 接单。
     *
     * @param expectedVersion 前端拿到的订单版本，用于乐观并发
     * @param idempotencyKey  同一司机同一次点击的重试键
     */
    AcceptResult accept(String orderId, String driverId, long expectedVersion, String idempotencyKey);

    /**
     * 派单轮次耗尽/无可用候选时回写 A（IF-07 的 NO_DRIVER 事实）。
     *
     * <p>只记录事件，<b>不把订单置为失败终态</b>——订单保持待接单，可继续由后续派单或超时规则处理。</p>
     */
    void recordNoDriverAvailable(String orderId);
}
