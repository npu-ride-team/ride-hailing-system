package cn.npu.ride;

import java.util.Arrays;
import java.util.Optional;

/** 接单后的行程主线。对外动作名、审计事件、前置状态和目标状态在此对应。 */
public enum DriverStep {
    DEPART_PICKUP("depart", "ACCEPTED", "PICKING_UP"),
    ARRIVE_PICKUP("arrive", "PICKING_UP", "ARRIVED"),
    BOARD("start", "ARRIVED", "IN_PROGRESS"),
    ARRIVE_DEST("finish", "IN_PROGRESS", "FINISHED"),
    REQUEST_PAY("request-payment", "FINISHED", "PAYMENT_REQUESTED");

    public final String event;
    public final String from;
    public final String to;

    DriverStep(String event, String from, String to) {
        this.event = event;
        this.from = from;
        this.to = to;
    }

    public static Optional<DriverStep> forEvent(String event) {
        return Arrays.stream(values()).filter(step -> step.event.equals(event)).findFirst();
    }
}
