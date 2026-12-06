package com.rh.web3;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.api.ApiResponse;
import com.rh.common.error.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 内部接口守卫：{@code /internal/v1/**} 必须携带 {@code X-Internal-Token}。
 *
 * <p>校验失败返回 <b>404</b>（不是 401/403）：对外表现为接口不存在，避免内部能力被探测
 * （service-catalog §4.1）。令牌比较使用定长比较，避免时序侧信道。</p>
 */
public class InternalTokenFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Internal-Token";

    private final RhInternalProperties properties;
    private final ObjectMapper objectMapper;

    public InternalTokenFilter(RhInternalProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        String expected = properties.getToken();
        String actual = request.getHeader(HEADER);

        if (expected == null || expected.isBlank() || actual == null || !constantTimeEquals(expected, actual)) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            ApiResponse<Void> body = ApiResponse.fail(ErrorCode.RESOURCE_NOT_FOUND);
            response.getWriter().write(objectMapper.writeValueAsString(body));
            return;
        }

        chain.doFilter(request, response);
    }

    private boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }
}
