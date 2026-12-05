package com.rh.notify.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.notify.domain.model.TicketClaims;
import com.rh.notify.domain.service.ConnectionRegistry;
import com.rh.notify.domain.service.TicketService;
import com.rh.web3.AuthContext;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * SSE 连接端点。
 *
 * <p>鉴权链路：{@code POST /api/sse/ticket}（带令牌）→ 一次性 ticket → {@code GET /api/connect?ticket=}。
 * 不用长期令牌进 URL，避免它出现在代理日志、浏览器历史与 Referer 里。</p>
 *
 * <p>代理注意：必须回 {@code X-Accel-Buffering: no} 与 {@code Cache-Control: no-cache}，
 * 否则 Nginx 会缓冲事件导致"连上了但收不到"。</p>
 */
@RestController
public class SseController {

    private final TicketService ticketService;
    private final ConnectionRegistry registry;
    private final ObjectMapper objectMapper;

    public SseController(TicketService ticketService, ConnectionRegistry registry, ObjectMapper objectMapper) {
        this.ticketService = ticketService;
        this.registry = registry;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/api/sse/ticket")
    public ApiResponse<TicketService.Ticket> ticket(AuthContext auth) {
        TicketService.Ticket ticket = ticketService.issue(auth);
        return ApiResponse.ok(ticket);
    }

    /**
     * 建立 SSE 连接。
     *
     * <p><b>返回类型必须是 {@link SseEmitter} 本身</b>：一旦包成 {@code ResponseEntity<SseEmitter>}，
     * Spring 会走 {@code HttpEntityMethodProcessor} + 消息转换器，报
     * "No converter for SseEmitter with preset Content-Type text/event-stream"。
     * 失败分支则手工写 JSON 并返回 null（框架不再接管响应体）。</p>
     */
    @GetMapping("/api/connect")
    public SseEmitter connect(@RequestParam(required = false) String ticket,
                              HttpServletResponse response) throws IOException {
        Optional<TicketClaims> claims = ticketService.consume(ticket);
        if (claims.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write(
                    objectMapper.writeValueAsString(ApiResponse.fail(ErrorCode.SSE_TICKET_INVALID)));
            return null;
        }

        TicketClaims identity = claims.get();
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        // 关键：告诉 Nginx 等反代不要缓冲，否则"连上了但收不到事件"
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader(HttpHeaders.CONNECTION, "keep-alive");

        return registry.register(new ConnectionRegistry.ConnectionKey(identity.userId(), identity.role()));
    }

    @GetMapping("/api/close")
    public ApiResponse<Void> close(AuthContext auth) {
        registry.closeUser(auth.userId(), auth.role());
        return ApiResponse.ok();
    }

    /** 实时链路自检（管理端监控页与排障用）。 */
    @GetMapping("/api/notify/stats")
    public ApiResponse<Map<String, Object>> stats(AuthContext auth) {
        if (!auth.isAdmin() && !auth.isDriver()) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("connections", registry.connectionCount());
        data.put("onlineUsers", registry.onlineUserCount());
        return ApiResponse.ok(data);
    }
}
