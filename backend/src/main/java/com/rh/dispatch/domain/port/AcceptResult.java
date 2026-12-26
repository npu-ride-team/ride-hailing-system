package com.rh.dispatch.domain.port;

/**
 * 接单结果。
 *
 * <p>
 * 接单是 A 的写操作，C 只是调用方：<b>只有 A 返回成功后才允许显示"接单成功"</b>， 不允许 C 先行改本地任务状态造成"假接单"。
 * </p>
 */
public sealed interface AcceptResult {

    /** 接单成功，返回订单真实新状态与版本。 */
    record Accepted(int status, long version) implements AcceptResult {
    }

    /** 业务拒绝（他人已接、版本冲突、状态不符、订单不存在），附当前事实便于前端刷新。 */
    record Conflict(String code, String message, Integer currentStatus, Long currentVersion,
        String driverId) implements AcceptResult {
    }
}
