package io.lumina.framework.web;

import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Arrays;

/**
 * 权限校验拦截器
 *
 * <p>校验用户是否拥有端点声明的 {@link RequirePermission}：方法级优先，其次类级；
 * 多个权限码默认持有任一即可，{@code requireAll = true} 时需要全部。超级管理员直接放行。
 * 没有声明权限的端点不校验；没有身份（未经网关认证的直连请求）按未认证拒绝。
 *
 * <p>拦截范围见 {@link IdentityWebAutoConfiguration} 与 {@code lumina.security.permission-check.scope}。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
@Component
public class PermissionCheckInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }

        RequirePermission required = AnnotatedElementUtils.findMergedAnnotation(
                handlerMethod.getMethod(), RequirePermission.class);
        if (required == null) {
            required = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getBeanType(), RequirePermission.class);
        }
        if (required == null || required.value().length == 0) {
            return true;
        }

        checkPermission(required);
        return true;
    }

    /**
     * 校验权限
     */
    private void checkPermission(RequirePermission required) {
        String[] requiredPermissions = required.value();

        // 没有身份 = 请求没有经过网关 / JWT 过滤器认证（或绕过了它们），按未认证拒绝。
        // Agent 凭据是独立身份（userId 为空但 agentId 非空），同样视为已认证主体
        if (BaseContext.getUserId() == null && BaseContext.getAgentId() == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "未认证：缺少有效的登录凭证或 API Token");
        }

        // 超级管理员拥有所有权限
        if (BaseContext.isSuperAdmin()) {
            log.debug("超级管理员，权限校验通过");
            return;
        }

        String[] userPermissions = BaseContext.getPermissions();
        if (userPermissions == null || userPermissions.length == 0) {
            throw new BusinessException(ErrorCode.PERMISSION_DENIED, "没有权限，无权访问");
        }

        boolean hasPermission = required.requireAll()
                ? Arrays.stream(requiredPermissions).allMatch(code -> contains(userPermissions, code))
                : Arrays.stream(requiredPermissions).anyMatch(code -> contains(userPermissions, code));

        if (!hasPermission) {
            throw new BusinessException(ErrorCode.PERMISSION_DENIED,
                    "权限不足，需要权限: " + String.join(", ", requiredPermissions));
        }

        log.debug("权限校验通过: {}", Arrays.toString(requiredPermissions));
    }

    private static boolean contains(String[] codes, String code) {
        return Arrays.stream(codes).anyMatch(code::equals);
    }
}
