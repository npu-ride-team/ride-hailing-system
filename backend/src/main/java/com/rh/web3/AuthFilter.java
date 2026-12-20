package com.rh.web3;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rh.common.api.ApiResponse;
import com.rh.common.error.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * 身份解析过滤器：把请求头解析成 {@link AuthContext} 放到 request attribute，
 * 由 {@link AuthContextArgumentResolver} 注入到 controller 参数。
 *
 * <p>本过滤器只做"身份来源"这一件事；<b>资源归属校验由业务层完成</b>
 * （网关做签名与角色校验、服务做归属校验，二者不可互相替代，service-catalog §4.2）。</p>
 */
public class AuthFilter extends OncePerRequestFilter {

    public static final String ATTRIBUTE = "rh.auth.context";

    private static final Set<String> ROLES = Set.of("PASSENGER", "DRIVER", "ADMIN");
    private static final AntPathMatcher MATCHER = new AntPathMatcher();

    private final RhAuthProperties properties;
    private final ObjectMapper objectMapper;
    private final IdentityTokenResolver tokenResolver;

    public AuthFilter(RhAuthProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, null);
    }

    public AuthFilter(RhAuthProperties properties, ObjectMapper objectMapper,
                      IdentityTokenResolver tokenResolver) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.tokenResolver = tokenResolver;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path.startsWith("/internal/") || path.startsWith("/actuator") || path.startsWith("/error")) {
            return true;
        }
        if (path.equals("/") || path.startsWith("/assets") || path.startsWith("/favicon")) {
            return true;
        }
        for (String pattern : properties.getAnonymousPaths()) {
            if (MATCHER.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        // 有真实登录令牌时以令牌为准，不能靠客户端自带的 X-Dev-* 冒充身份。
        AuthContext tokenContext = resolveByToken(request);
        if (tokenContext != null) {
            request.setAttribute(ATTRIBUTE, tokenContext);
            chain.doFilter(request, response);
            return;
        }
        // 已发送但过期、撤销或不合法的令牌不能降级成开发身份。
        if (tokenResolver != null) {
            writeUnauthorized(response);
            return;
        }

        String userId;
        String role;
        String terminal;

        if (properties.getMode() == RhAuthProperties.Mode.DEV_HEADERS) {
            userId = header(request, properties.getDevUserIdHeader());
            role = header(request, properties.getDevRoleHeader());
            terminal = firstNonBlank(header(request, properties.getDevTerminalHeader()), defaultTerminal(role));
        } else {
            userId = header(request, properties.getGatewayUserIdHeader());
            role = header(request, properties.getGatewayRoleHeader());
            terminal = firstNonBlank(header(request, properties.getGatewayTerminalHeader()), defaultTerminal(role));
        }

        if (userId == null || role == null || !ROLES.contains(role.toUpperCase())) {
            writeUnauthorized(response);
            return;
        }

        request.setAttribute(ATTRIBUTE, new AuthContext(userId, role.toUpperCase(), terminal.toLowerCase()));
        chain.doFilter(request, response);
    }

    /**
     * 统一单体没有独立网关注入身份头，此时使用与登录接口共用的 Bearer 会话。
     * 统一单体有令牌解析器，不允许通过用户自带的开发身份头绕过登录。
     */
    private AuthContext resolveByToken(HttpServletRequest request) {
        if (tokenResolver == null) {
            return null;
        }
        String authorization = request.getHeader("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return null;
        }
        String token = authorization.substring("Bearer ".length()).trim();
        return token.isEmpty() ? null : tokenResolver.resolve(token);
    }

    private String header(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }

    private String defaultTerminal(String role) {
        if (role == null) {
            return "passenger";
        }
        return switch (role.toUpperCase()) {
            case "DRIVER" -> "driver";
            case "ADMIN" -> "admin";
            default -> "passenger";
        };
    }

    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        ApiResponse<Void> body = ApiResponse.fail(ErrorCode.UNAUTHENTICATED);
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }
}
