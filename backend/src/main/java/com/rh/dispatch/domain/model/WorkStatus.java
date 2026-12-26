package com.rh.dispatch.domain.model;

/**
 * 司机工作状态（C 维护，service-catalog §5.4）。
 *
 * <p>
 * 与 B 维护的"资格状态"是两件事：管理端展示时需要组合 {@code qualificationStatus + workStatus}，禁止合并成一个含义不清的 status。
 * </p>
 */
public enum WorkStatus {
    /** 未出车 */
    OFFLINE,
    /** 已出车、可接单 */
    ONLINE,
    /** 有进行中的订单 */
    BUSY
}
