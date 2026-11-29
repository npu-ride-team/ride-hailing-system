package com.rh.notify.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 消息服务参数（前缀 {@code rh.notify}）。 */
@ConfigurationProperties(prefix = "rh.notify")
public class NotifyProperties {

    /** SSE 心跳间隔（秒）。客户端看门狗按 3 个周期判定假死。 */
    private int heartbeatSeconds = 15;

    /** 一次性 ticket 有效期（秒）。 */
    private int ticketTtlSeconds = 60;

    /** 事件保留天数（超过可清理）。 */
    private int eventRetentionDays = 7;

    /** 单次投递写超时（毫秒）。 */
    private int deliveryTimeoutMs = 2000;

    public int getHeartbeatSeconds() {
        return heartbeatSeconds;
    }

    public void setHeartbeatSeconds(int heartbeatSeconds) {
        this.heartbeatSeconds = heartbeatSeconds;
    }

    public int getTicketTtlSeconds() {
        return ticketTtlSeconds;
    }

    public void setTicketTtlSeconds(int ticketTtlSeconds) {
        this.ticketTtlSeconds = ticketTtlSeconds;
    }

    public int getEventRetentionDays() {
        return eventRetentionDays;
    }

    public void setEventRetentionDays(int eventRetentionDays) {
        this.eventRetentionDays = eventRetentionDays;
    }

    public int getDeliveryTimeoutMs() {
        return deliveryTimeoutMs;
    }

    public void setDeliveryTimeoutMs(int deliveryTimeoutMs) {
        this.deliveryTimeoutMs = deliveryTimeoutMs;
    }
}
