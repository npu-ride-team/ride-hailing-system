package com.rh.notify.api;

import com.rh.common.api.ApiResponse;
import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import com.rh.notify.domain.model.TicketClaims;
import com.rh.notify.domain.service.ConnectionRegistry;
import com.rh.notify.domain.service.TicketService;
import com.rh.web3.AuthContext;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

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

    public SseController(TicketService ticketService, ConnectionRegistry registry) {
        this.ticketService = ticketService;
        this.registry = registry;
    }

    @PostMapping("/api/sse/ticket")
    public ApiResponse<TicketService.Ticket> ticket(AuthContext auth) {
        TicketService.Ticket ticket = ticketService.issue(auth);
        return ApiResponse.ok(ticket);
    }

    /**
     * 建立 SSE 连接。故意不用 {@code produces} 限定：失败时要能返回 JSON，
     * 只有成功分支才把 Content-Type 设成 {@code text/event-stream}。
     */
    @GetMapping("/api/connect")
    public ResponseEntity<?> connect(@RequestParam(required = false) String ticket) {
        Optional<TicketClaims> claims = ticketService.consume(ticket);
        if (claims.isEmpty()) {
            return ResponseEntity.status(401)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(ApiResponse.fail(ErrorCode.SSE_TICKET_INVALID));
        }

        TicketClaims identity = claims.get();
        SseEmitter emitter = registry.register(
                new ConnectionRegistry.ConnectionKey(identity.userId(), identity.role()));

        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .header("X-Accel-Buffering", "no")
                .header(HttpHeaders.CONNECTION, "keep-alive")
                .body(emitter);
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
