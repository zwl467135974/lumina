package io.lumina.common.identity;

/**
 * 认证链路共享的缓存键
 *
 * <p>网关（WebFlux，只依赖 common）、单体过滤器和 base 服务读写同一批键：
 * 键名只在这里定义一次，避免三处各写一份字符串。任何一处都不得把带 Token 的键写进日志。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class IdentityCacheKeys {

    /** 已登出 / 已撤销的 JWT（按 Token 全文） */
    public static final String TOKEN_BLACKLIST_PREFIX = "token:blacklist:";

    /** 用户身份快照（JSON）：角色、权限、启用状态、会话下限 */
    public static final String USER_IDENTITY_PREFIX = "user:identity:";

    /** 租户状态（JSON）：启用状态与有效期 */
    public static final String TENANT_STATE_PREFIX = "tenant:state:";

    private IdentityCacheKeys() {
    }

    public static String tokenBlacklist(String token) {
        return TOKEN_BLACKLIST_PREFIX + token;
    }

    public static String userIdentity(Long userId) {
        return USER_IDENTITY_PREFIX + userId;
    }

    public static String tenantState(Long tenantId) {
        return TENANT_STATE_PREFIX + tenantId;
    }
}
