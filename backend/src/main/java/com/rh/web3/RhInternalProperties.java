package com.rh.web3;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 服务间内部调用配置。
 *
 * <p>
 * {@code /internal/v1/**} 只允许带 {@code X-Internal-Token} 的服务调用；校验失败一律返回 404， 对外表现为"接口不存在"，避免内部能力被探测（service-catalog
 * §4.1）。
 * </p>
 */
@ConfigurationProperties(prefix = "rh.internal")
public class RhInternalProperties {

    /** 由部署环境注入，不入库、不写日志。为空时拒绝所有内部调用。 */
    private String token = "";

    /** 内部调用是否要求来源网段限制（容器网络内启用；本地开发关闭）。 */
    private boolean enforceNetwork = false;

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public boolean isEnforceNetwork() {
        return enforceNetwork;
    }

    public void setEnforceNetwork(boolean enforceNetwork) {
        this.enforceNetwork = enforceNetwork;
    }
}
