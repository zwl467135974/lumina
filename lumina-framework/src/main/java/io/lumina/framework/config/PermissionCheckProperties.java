package io.lumina.framework.config;

import lombok.Data;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 权限校验配置（lumina.security.permission-check.*）
 *
 * <p>{@code scope} 决定 {@link io.lumina.framework.web.PermissionCheckInterceptor} 的拦截范围：
 * <ul>
 *   <li>{@code all}（默认）：{@code /api/**}——所有模块带 {@code @RequirePermission} 的端点都会被校验</li>
 *   <li>{@code base-only}：仅 {@code /api/v1/base/**}——v3.15 之前的行为，升级后如需临时回退可用</li>
 * </ul>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@Component
@ConfigurationProperties(prefix = "lumina.security.permission-check")
public class PermissionCheckProperties implements InitializingBean {

    public static final String SCOPE_ALL = "all";

    public static final String SCOPE_BASE_ONLY = "base-only";

    /** 校验范围：all | base-only */
    private String scope = SCOPE_ALL;

    public boolean isBaseOnly() {
        return SCOPE_BASE_ONLY.equalsIgnoreCase(scope);
    }

    @Override
    public void afterPropertiesSet() {
        if (!SCOPE_ALL.equalsIgnoreCase(scope) && !SCOPE_BASE_ONLY.equalsIgnoreCase(scope)) {
            throw new IllegalStateException(
                    "lumina.security.permission-check.scope 只支持 " + SCOPE_ALL + " / " + SCOPE_BASE_ONLY
                            + "，当前值: " + scope);
        }
    }
}
