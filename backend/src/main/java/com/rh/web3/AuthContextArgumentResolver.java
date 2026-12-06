package com.rh.web3;

import com.rh.common.error.BizException;
import com.rh.common.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

/**
 * 把 {@link AuthFilter} 解析出的身份注入 controller 参数：
 * {@code public ApiResponse<X> foo(AuthContext auth, ...)}。
 *
 * <p>业务代码不接触 HttpServletRequest，也不允许从请求体/参数里取 userId（INV-03）。</p>
 */
public class AuthContextArgumentResolver implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return AuthContext.class.equals(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                                  NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
        HttpServletRequest request = webRequest.getNativeRequest(HttpServletRequest.class);
        Object context = request == null ? null : request.getAttribute(AuthFilter.ATTRIBUTE);
        if (context == null) {
            throw new BizException(ErrorCode.UNAUTHENTICATED);
        }
        return context;
    }
}
