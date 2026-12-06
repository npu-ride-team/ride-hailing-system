package com.rh.notify.api;

import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.notify.domain.model.PushCommand;
import com.rh.notify.domain.service.DeliveryService;
import com.rh.web3.RhInternalProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/**
 * 服务端推送入口。
 *
 * <p>路径沿用原文 {@code POST /api/push}，但<b>只允许内部调用</b>：必须携带
 * {@code X-Internal-Token}，普通终端一律 403（service-catalog §6.8）。</p>
 */
@RestController
@RequestMapping("/api/push")
public class PushController {

    /**
     * 请求体。刻意不用 {@code @Valid}：本端点必须先校验内部令牌再校验参数，
     * 否则未授权调用会先收到 400 而不是 403，泄露字段结构。
     */
    public record PushRequest(
            String eventId,
            String eventType,
            String orderId,
            Long bizVersion,
            String producer,
            List<PushCommand.Target> targets,
            Map<String, Object> payload) {
    }

    private final DeliveryService deliveryService;
    private final RhInternalProperties internalProperties;

    public PushController(DeliveryService deliveryService, RhInternalProperties internalProperties) {
        this.deliveryService = deliveryService;
        this.internalProperties = internalProperties;
    }

    @PostMapping
    public ApiResponse<PushCommand.Receipt> push(HttpServletRequest httpRequest,
                                                 @RequestBody PushRequest request) {
        // 先鉴权再校验参数：未授权调用一律 403，不泄露字段校验细节
        requireInternal(httpRequest);
        validate(request);

        PushCommand.Receipt receipt = deliveryService.push(new PushCommand(
                request.eventId(),
                request.eventType(),
                request.orderId(),
                request.bizVersion(),
                request.producer(),
                request.targets(),
                request.payload() == null ? Map.of() : request.payload()));

        return ApiResponse.ok(receipt);
    }

    private void validate(PushRequest request) {
        if (request == null || request.eventId() == null || request.eventId().isBlank()) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "eventId", "eventId 不能为空");
        }
        if (request.eventType() == null || request.eventType().isBlank()) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "eventType", "eventType 不能为空");
        }
        if (request.targets() == null || request.targets().isEmpty()) {
            throw BizException.ofField(ErrorCode.INVALID_PARAM, "targets", "targets 不能为空");
        }
    }

    private void requireInternal(HttpServletRequest request) {
        String expected = internalProperties.getToken();
        String actual = request.getHeader("X-Internal-Token");
        boolean ok = expected != null && !expected.isBlank() && actual != null
                && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            throw new BizException(ErrorCode.FORBIDDEN, "该接口仅限服务端内部调用");
        }
    }
}
