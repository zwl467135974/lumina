package io.lumina.framework.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 会话撤销校验配置（lumina.security.revocation.*）
 *
 * <p>每个请求都要到 Redis 确认"这个 Token 没有被撤销"。Redis 不可读时的行为由 fail-mode 决定：
 * <ul>
 *   <li>{@code closed}（默认）：无法确认就拒绝，返回 503。撤销保证不因基础设施故障而失效，
 *       前端收到 503 只提示"服务暂不可用"，不会把用户踢到登录页</li>
 *   <li>{@code open}：退回只信 JWT claims 的行为（签发后 7 天内停用、改权限都不生效）。
 *       仅在明确接受这一代价时使用，启动时会打告警</li>
 * </ul>
 *
 * <p>网关模块不依赖 framework，用 {@code lumina.security.revocation.fail-mode} 同名配置自行读取。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@Component
@ConfigurationProperties(prefix = "lumina.security.revocation")
public class RevocationProperties {

    /** Redis 不可读时是否拒绝请求 */
    public enum FailMode {
        /** 拒绝（503） */
        CLOSED,
        /** 按 JWT claims 降级放行 */
        OPEN
    }

    private FailMode failMode = FailMode.CLOSED;

    public boolean isFailClosed() {
        return failMode == FailMode.CLOSED;
    }
}
