package com.rh.notify.domain.model;

/**
 * SSE 连接票据声明（绑定身份，单次使用，60s 有效）。
 *
 * <p>
 * 为什么需要 ticket：{@code EventSource} 无法自定义请求头，把长期令牌放进 URL 会进 浏览器历史、代理日志与 Referer。一次性短票既满足鉴权，又不泄露令牌（service-catalog
 * §4.2.1）。
 * </p>
 */
public record TicketClaims(String userId, String role, String terminal, String sessionRef) {

    public String encode() {
        return userId + "|" + role + "|" + terminal + (sessionRef == null ? "" : "|" + sessionRef);
    }

    public static TicketClaims decode(String raw) {
        if (raw == null) {
            return null;
        }
        String[] parts = raw.split("\\|");
        if (parts.length != 3 && parts.length != 4) {
            return null;
        }
        return new TicketClaims(parts[0], parts[1], parts[2], parts.length == 4 ? parts[3] : null);
    }
}
