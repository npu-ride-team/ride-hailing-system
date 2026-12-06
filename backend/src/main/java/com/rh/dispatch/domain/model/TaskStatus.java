package com.rh.dispatch.domain.model;

/** 派单任务状态（C 维护，service-catalog §5.4）。一行 = 一轮尝试。 */
public enum TaskStatus {
    CREATED,
    PUSHED,
    ACCEPTED,
    REJECTED,
    EXPIRED,
    CANCELLED;

    public boolean active() {
        return this == CREATED || this == PUSHED || this == ACCEPTED;
    }
}
