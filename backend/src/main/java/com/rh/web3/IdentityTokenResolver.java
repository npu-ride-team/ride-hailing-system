package com.rh.web3;

/**
 * 令牌身份解析扩展点。
 *
 * <p>
 * 独立微服务可以只信任网关注入的身份头；统一单体没有独立网关，因此由应用层实现本接口， 用同一套登录会话解析 {@code Authorization: Bearer}。模块本身不依赖具体认证实现。
 * </p>
 */
public interface IdentityTokenResolver {

    /** 令牌无效或过期时返回 {@code null}。 */
    AuthContext resolve(String bearerToken);
}
