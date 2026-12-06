package com.rh.web3;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 鉴权相关配置。
 *
 * <p>{@code rh.auth.mode}：</p>
 * <ul>
 *   <li>{@code dev-headers} —— 网关（B 侧）尚未就绪时的本地联调模式，直接读
 *       {@code X-Dev-User-Id / X-Dev-Role / X-Dev-Terminal}；<b>严禁用于任何联网环境</b>，
 *       {@code prod} profile 启动时会被强制拒绝。</li>
 *   <li>{@code gateway} —— 生产口径：只信任网关注入的 {@code X-Auth-*} 头，
 *       客户端自带的同名头必须由网关剥离。</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "rh.auth")
public class RhAuthProperties {

    public enum Mode {
        DEV_HEADERS, GATEWAY
    }

    private Mode mode = Mode.DEV_HEADERS;

    /** 放行（不做身份校验）的路径前缀，例如 SSE 建连由 ticket 鉴权。 */
    private String[] anonymousPaths = {"/api/connect"};

    private String devUserIdHeader = "X-Dev-User-Id";
    private String devRoleHeader = "X-Dev-Role";
    private String devTerminalHeader = "X-Dev-Terminal";

    private String gatewayUserIdHeader = "X-Auth-User-Id";
    private String gatewayRoleHeader = "X-Auth-Role";
    private String gatewayTerminalHeader = "X-Auth-Terminal";

    public Mode getMode() {
        return mode;
    }

    public void setMode(Mode mode) {
        this.mode = mode;
    }

    public String[] getAnonymousPaths() {
        return anonymousPaths;
    }

    public void setAnonymousPaths(String[] anonymousPaths) {
        this.anonymousPaths = anonymousPaths;
    }

    public String getDevUserIdHeader() {
        return devUserIdHeader;
    }

    public void setDevUserIdHeader(String devUserIdHeader) {
        this.devUserIdHeader = devUserIdHeader;
    }

    public String getDevRoleHeader() {
        return devRoleHeader;
    }

    public void setDevRoleHeader(String devRoleHeader) {
        this.devRoleHeader = devRoleHeader;
    }

    public String getDevTerminalHeader() {
        return devTerminalHeader;
    }

    public void setDevTerminalHeader(String devTerminalHeader) {
        this.devTerminalHeader = devTerminalHeader;
    }

    public String getGatewayUserIdHeader() {
        return gatewayUserIdHeader;
    }

    public void setGatewayUserIdHeader(String gatewayUserIdHeader) {
        this.gatewayUserIdHeader = gatewayUserIdHeader;
    }

    public String getGatewayRoleHeader() {
        return gatewayRoleHeader;
    }

    public void setGatewayRoleHeader(String gatewayRoleHeader) {
        this.gatewayRoleHeader = gatewayRoleHeader;
    }

    public String getGatewayTerminalHeader() {
        return gatewayTerminalHeader;
    }

    public void setGatewayTerminalHeader(String gatewayTerminalHeader) {
        this.gatewayTerminalHeader = gatewayTerminalHeader;
    }
}
