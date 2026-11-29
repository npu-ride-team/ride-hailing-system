package com.rh.dispatch.infra.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

/**
 * 依赖调用的统一错误映射。
 *
 * <p>"超时"与"不可用"必须区分（service-catalog §9）：超时 → 504 并提示"处理中/可重试"，
 * 不可用 → 503。绝不把上游失败包装成"操作成功"。</p>
 */
public final class UpstreamSupport {

    private static final Logger log = LoggerFactory.getLogger(UpstreamSupport.class);

    private UpstreamSupport() {
    }

    /** 调用失败时抛出：网络/超时 → 504，其它 → 503。 */
    public static BizException failure(String service, String action, RestClientException ex) {
        if (ex instanceof ResourceAccessException) {
            log.warn("依赖超时 service={} action={} error={}", service, action, ex.getMessage());
            return new BizException(ErrorCode.UPSTREAM_TIMEOUT,
                    "依赖服务（" + service + "）响应超时，请稍后重试");
        }
        log.warn("依赖不可用 service={} action={} error={}", service, action, ex.getMessage());
        return new BizException(ErrorCode.UPSTREAM_UNAVAILABLE,
                "依赖服务（" + service + "）暂时不可用，请稍后重试");
    }

    /** 解析统一响应体，取 {@code data}；业务码非成功时抛异常。 */
    public static JsonNode unwrap(String body, ObjectMapper mapper, String service) {
        if (body == null || body.isBlank()) {
            throw new BizException(ErrorCode.UPSTREAM_UNAVAILABLE, "依赖服务（" + service + "）返回空响应");
        }
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (Exception ex) {
            throw new BizException(ErrorCode.UPSTREAM_UNAVAILABLE, "依赖服务（" + service + "）返回格式异常");
        }
        JsonNode codeNode = root.path("code");
        if (codeNode.isMissingNode() || codeNode.isNull()) {
            // 非统一包装的响应：直接把根节点当 data，兼容过渡期实现
            return root;
        }
        String code = codeNode.asText();
        boolean success = "0".equals(code) || "200".equals(code) || "OK".equalsIgnoreCase(code);
        if (!success) {
            String message = root.path("message").asText("依赖服务返回失败");
            log.info("依赖业务失败 service={} code={} message={}", service, code, message);
            throw new BizException(ErrorCode.UPSTREAM_UNAVAILABLE, message);
        }
        return root.path("data");
    }
}
