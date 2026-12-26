package com.rh.dispatch.domain.event;

/** 事务提交后再寻找待匹配订单，避免持有司机行锁时反向获取订单锁。 */
public record DriverAvailable(String driverId) {
}
