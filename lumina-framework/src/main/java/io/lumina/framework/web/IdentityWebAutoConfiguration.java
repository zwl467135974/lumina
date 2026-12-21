package io.lumina.framework.web;

import io.lumina.framework.config.GatewayTrustProperties;
import io.lumina.framework.config.PermissionCheckProperties;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 身份传递与权限校验的 WebMvc 自动配置
 *
 * <p>为所有引入 lumina-framework 的 MVC 服务注册三个拦截器：
 * <ol>
 *   <li>{@link GatewayTrustInterceptor}（order=0）：配置了内部令牌时，只接受经网关转发的请求</li>
 *   <li>{@link TenantIsolationInterceptor}（order=1）：把网关 / JWT 过滤器注入的身份头写入 BaseContext</li>
 *   <li>{@link PermissionCheckInterceptor}（order=2）：校验端点上的 {@code @RequirePermission}</li>
 * </ol>
 * 三者都在日志上下文拦截器（order=10）之前。
 *
 * <p>覆盖范围是网关会认证的全部路径：业务 API（{@code /api/**}）与开放协议面（{@code /v1/**}，
 * OpenAI 兼容与 A2A，由 API Token 认证）。v3.15 之前身份拦截器只覆盖 {@code /api/**}，
 * {@code /v1/**} 上的请求从不读取身份头，一律按租户 0 执行。
 *
 * <p>权限校验的范围由 {@code lumina.security.permission-check.scope} 决定：
 * {@code all}（默认）校验上述全部路径；{@code base-only} 只校验 {@code /api/v1/base/**}
 * （v3.15 之前的行为，升级后如需临时回退可用）。
 *
 * <p>仅对 Servlet（MVC）服务生效；WebFlux 服务（如 gateway）不加载。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@AutoConfiguration
@ConditionalOnClass(WebMvcConfigurer.class)
public class IdentityWebAutoConfiguration implements WebMvcConfigurer {

    /** 网关会认证的全部路径：业务 API + 开放协议面 */
    static final String[] AUTHENTICATED_PATTERNS = {"/api/**", "/v1/**"};

    /** v3.15 之前权限拦截器只覆盖的范围 */
    static final String[] BASE_ONLY_PATTERNS = {"/api/v1/base/**"};

    private final GatewayTrustInterceptor gatewayTrustInterceptor;

    private final TenantIsolationInterceptor tenantIsolationInterceptor;

    private final PermissionCheckInterceptor permissionCheckInterceptor;

    private final PermissionCheckProperties permissionCheckProperties;

    public IdentityWebAutoConfiguration(GatewayTrustInterceptor gatewayTrustInterceptor,
                                        TenantIsolationInterceptor tenantIsolationInterceptor,
                                        PermissionCheckInterceptor permissionCheckInterceptor,
                                        PermissionCheckProperties permissionCheckProperties) {
        this.gatewayTrustInterceptor = gatewayTrustInterceptor;
        this.tenantIsolationInterceptor = tenantIsolationInterceptor;
        this.permissionCheckInterceptor = permissionCheckInterceptor;
        this.permissionCheckProperties = permissionCheckProperties;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 0. 信任来源：不可信的请求不初始化身份
        registry.addInterceptor(gatewayTrustInterceptor)
                .addPathPatterns(AUTHENTICATED_PATTERNS)
                .order(0);

        // 1. 租户拦截器优先：先有身份，权限校验才有依据
        registry.addInterceptor(tenantIsolationInterceptor)
                .addPathPatterns(AUTHENTICATED_PATTERNS)
                .order(1);

        // 2. 权限校验：默认覆盖全部已认证路径，所有模块的注解都生效
        registry.addInterceptor(permissionCheckInterceptor)
                .addPathPatterns(permissionCheckProperties.isBaseOnly() ? BASE_ONLY_PATTERNS : AUTHENTICATED_PATTERNS)
                .excludePathPatterns(
                        "/api/v1/base/auth/login",      // 登录接口本身没有权限注解，保留排除以兼容旧配置
                        "/actuator/**"                   // 监控端点
                )
                .order(2);
    }

    /**
     * SSE 请求的异常按"HTTP 状态 + R JSON"写出（GlobalExceptionHandler 的 200 + JSON 约定在
     * 只接受 text/event-stream 的请求上会因内容协商失败变成 500）；order 为 HIGHEST_PRECEDENCE，
     * 先于 GlobalExceptionHandler 的复合解析器执行
     */
    @Bean
    public EventStreamExceptionResolver eventStreamExceptionResolver() {
        return new EventStreamExceptionResolver();
    }
}
