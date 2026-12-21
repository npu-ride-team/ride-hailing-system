package com.rh.web3;

/**
 * 调用方身份（来自令牌上下文，不由请求体决定 —— service-catalog INV-03）。
 *
 * @param userId   业务主体 ID，字符串
 * @param role     PASSENGER / DRIVER / ADMIN
 * @param terminal passenger / driver / admin
 */
public record AuthContext(String userId, String role, String terminal,
                          @com.fasterxml.jackson.annotation.JsonIgnore String sessionRef) {

    public AuthContext(String userId, String role, String terminal) {
        this(userId, role, terminal, null);
    }

    public boolean isDriver() {
        return "DRIVER".equals(role);
    }

    public boolean isPassenger() {
        return "PASSENGER".equals(role);
    }

    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }

    /** 资源归属校验：只有本人（或管理员）可访问。 */
    public boolean owns(String ownerId) {
        return isAdmin() || (ownerId != null && ownerId.equals(userId));
    }
}
