package io.lumina.base.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 租户登录配置（lumina.tenant.login.*）
 *
 * <p>登录时按下面的顺序识别租户：
 * <ol>
 *   <li>请求里的租户编码（登录页的"租户编码"字段；{@code PLATFORM} 保留给平台租户，即系统管理员所在的 tenant_id=0）</li>
 *   <li>访问域名：配置了 {@code base-domain} 时，{@code acme.app.example.com} 识别为租户 {@code ACME}，
 *       登录页据此隐藏租户字段</li>
 *   <li>都没有：默认登录平台租户（{@code allow-platform-login=true}），系统管理员无需填写编码；
 *       {@code require-code=true} 时改为拒绝</li>
 * </ol>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@Component
@ConfigurationProperties(prefix = "lumina.tenant.login")
public class TenantLoginProperties {

    /** 平台租户（系统管理员所在，tenant_id=0）的保留编码 */
    public static final String DEFAULT_PLATFORM_TENANT_CODE = "PLATFORM";

    /** 平台租户的保留编码：任何租户都不能使用它创建，登录时输入它即登录平台租户 */
    private String platformTenantCode = DEFAULT_PLATFORM_TENANT_CODE;

    /** 未提供租户编码也未识别出租户时，是否默认登录平台租户 */
    private boolean allowPlatformLogin = true;

    /** 是否必须提供租户编码（或经访问域名识别）；为 true 时上面的默认不再生效 */
    private boolean requireCode = false;

    /** 多租户子域名基域（如 app.example.com）；为空表示不按域名识别 */
    private String baseDomain = "";

    public boolean isSubdomainEnabled() {
        return StringUtils.hasText(baseDomain);
    }

    /** 平台租户编码（已去掉首尾空白） */
    public String normalizedPlatformTenantCode() {
        return platformTenantCode == null ? DEFAULT_PLATFORM_TENANT_CODE : platformTenantCode.trim().toUpperCase();
    }
}
