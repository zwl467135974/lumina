package io.lumina.standalone.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.base.service.ApiTokenService;
import io.lumina.base.service.UserIdentityService;
import io.lumina.common.util.JwtUtil;
import io.lumina.standalone.filter.StandaloneJwtFilter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 单体模式 Web 配置
 *
 * <p>注册 {@link StandaloneJwtFilter} 为最外层 Servlet Filter，替代 Gateway 的 JWT 认证。
 * 会话撤销状态（黑名单、身份快照、租户状态）由 base 的 {@link UserIdentityService} 经
 * RedisCacheManager 读取，与网关读的是同一份数据、同一段判定规则。
 *
 * <p>CORS 由 framework 模块的 WebMvcConfig 统一配置（读取 {@code lumina.cors.allowed-origins}），
 * 拦截器（GatewayTrustInterceptor / TenantIsolationInterceptor / PermissionCheckInterceptor）由 framework 的
 * IdentityWebAutoConfiguration 注册（v3.15 起从 base 下沉到 framework，单体与微服务两种模式共用），此处无需重复。
 *
 * @author Lumina Team
 * @since 3.4.0
 */
@Configuration
public class StandaloneWebConfig {

    @Bean
    public FilterRegistrationBean<StandaloneJwtFilter> jwtFilter(JwtUtil jwtUtil,
                                                                 WhitelistConfig whitelistConfig,
                                                                 UserIdentityService userIdentityService,
                                                                 ObjectMapper objectMapper,
                                                                 @Autowired(required = false) ApiTokenService apiTokenService) {
        // apiTokenService 可选注入：standalone 不启用 ApiToken 时为 null，filter 自动跳过 sk- 分支
        StandaloneJwtFilter filter = new StandaloneJwtFilter(jwtUtil, whitelistConfig,
                userIdentityService, objectMapper, apiTokenService);
        FilterRegistrationBean<StandaloneJwtFilter> registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns("/*");
        registration.setOrder(1);
        return registration;
    }
}
