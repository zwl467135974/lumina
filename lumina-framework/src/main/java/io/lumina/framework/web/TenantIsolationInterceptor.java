package io.lumina.framework.web;

import io.lumina.common.core.BaseContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 租户隔离拦截器
 *
 * <p>从 Gateway 传递的 Header 中提取用户信息，设置到 BaseContext。
 *
 * <p>放在 framework 而不是 base：每个业务服务（base / agent+notification / standalone）都要在
 * 请求线程里拿到身份。v3.15 之前它与 MyBatis 租户过滤一起只在 base 模块，而 Agent 服务的运行时
 * 依赖里没有 base——微服务模式下 Agent 服务既不读网关传来的身份，也没有租户 SQL 过滤。
 * 由 {@link IdentityWebAutoConfiguration} 注册，order=1，必须排在权限拦截器之前。
 *
 * <p>覆盖 {@code /api/**} 与 {@code /v1/**}：后者是 API Token 认证的开放协议面，
 * v3.15 之前不在拦截范围内，请求上的身份头无人读取，一律按租户 0 执行。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
@Component
public class TenantIsolationInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        populateContext(request);
        log.debug("租户隔离拦截器: userId={}, username={}, tenantId={}, agentId={}",
                BaseContext.getUserId(), BaseContext.getUsername(), BaseContext.getTenantId(),
                BaseContext.getAgentId());

        return true;
    }

    /**
     * 从网关/认证过滤器传递的身份头初始化 {@code BaseContext}
     *
     * <p>独立于拦截器机制暴露，供不走 Spring MVC 拦截器链的入口（如原生 Servlet 端点）复用：
     * 这些入口同样需要请求线程上有身份，租户 SQL 过滤与权限判定才有依据。
     */
    public static void populateContext(HttpServletRequest request) {
        String userIdHeader = request.getHeader("X-User-Id");
        String usernameHeader = request.getHeader("X-Username");
        String tenantIdHeader = request.getHeader("X-Tenant-Id");
        String rolesHeader = request.getHeader("X-Roles");
        String permissionsHeader = request.getHeader("X-Permissions");
        // Agent 身份头（Agent 凭据调用时由网关/过滤器注入）
        String agentIdHeader = request.getHeader("X-Agent-Id");

        // 初始化 BaseContext
        BaseContext.initFromHeaders(userIdHeader, usernameHeader, tenantIdHeader, rolesHeader, permissionsHeader,
                agentIdHeader);
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        // 请求完成后清除上下文，避免内存泄漏
        BaseContext.clear();
    }
}
