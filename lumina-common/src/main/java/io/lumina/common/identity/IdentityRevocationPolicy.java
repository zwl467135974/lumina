package io.lumina.common.identity;

import io.lumina.common.core.ErrorCode;
import org.springframework.util.StringUtils;

/**
 * 会话撤销判定（纯函数，网关与单体共用）
 *
 * <p>JWT 的签名与有效期由 {@code JwtUtil} 校验；本类回答的是"这个 Token 现在还作数吗"：
 * <ol>
 *   <li>是否已登出（按 Token 的黑名单）</li>
 *   <li>身份快照是否存在、版本是否受支持——不存在说明从未在本版本登录过或已被清理，要求重新登录</li>
 *   <li>账号是否仍启用</li>
 *   <li>签发时间是否不早于会话下限（强制下线、重置密码会抬高下限）</li>
 *   <li>所属租户是否启用且未到期</li>
 * </ol>
 *
 * <p>撤销状态存放在 Redis，Redis 不可读时按 fail-mode 处理：{@code closed}（默认）返回
 * {@link IdentityDecision#unavailable(String)}，{@code open} 退回只信 JWT claims 的旧行为。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class IdentityRevocationPolicy {

    /** 平台租户（系统管理员）没有租户行，不受租户状态约束 */
    public static final long PLATFORM_TENANT_ID = 0L;

    private IdentityRevocationPolicy() {
    }

    /**
     * 一次读取得到的撤销证据
     *
     * @param storeAvailable 存储是否可读；为 false 时其余字段无意义
     * @param blacklisted    Token 是否在黑名单中
     * @param identityJson   身份快照 JSON（按 Token 中的 userId 读取）
     * @param tenantJson     租户状态 JSON（按 Token 中的 tenantId 读取；平台租户为 null）
     */
    public record Evidence(boolean storeAvailable, boolean blacklisted,
                           String identityJson, String tenantJson) {

        public static Evidence unavailable() {
            return new Evidence(false, false, null, null);
        }
    }

    /**
     * 判定 Token 是否仍然有效（会话 + 租户）
     *
     * @param tokenIatEpochSecond Token 的签发时间（JWT iat）
     * @param claimedTenantId     Token 中声明的租户；null 按 0 处理
     * @param evidence            撤销证据
     * @param failClosed          存储不可读时是否拒绝
     * @param nowEpochSecond      当前时间（epoch 秒），用于租户有效期判断
     * @return 拒绝 / 不可用 / 放行（含身份快照；降级放行时身份为 null）
     */
    public static IdentityDecision evaluate(long tokenIatEpochSecond, Long claimedTenantId,
                                            Evidence evidence, boolean failClosed, long nowEpochSecond) {
        IdentityDecision session = evaluateSession(tokenIatEpochSecond, evidence, failClosed);
        if (!session.isAllowed() || session.isDegraded()) {
            return session;
        }
        return evaluateTenant(claimedTenantId, session.getIdentity(), evidence.tenantJson(), nowEpochSecond);
    }

    /**
     * 判定会话本身是否有效（登出、快照、账号、会话下限）
     *
     * @return 拒绝 / 不可用 / 放行（带身份快照；降级放行时身份为 null）
     */
    public static IdentityDecision evaluateSession(long tokenIatEpochSecond, Evidence evidence, boolean failClosed) {
        if (!evidence.storeAvailable()) {
            return failClosed
                    ? IdentityDecision.unavailable("撤销状态存储不可用（fail-closed）")
                    : IdentityDecision.degraded("撤销状态存储不可用，按 JWT claims 降级放行");
        }
        if (evidence.blacklisted()) {
            return IdentityDecision.revoked(ErrorCode.TOKEN_INVALID, "Token 已登出或撤销");
        }

        UserIdentitySnapshot identity = IdentitySnapshotCodec.read(evidence.identityJson(), UserIdentitySnapshot.class);
        if (identity == null || identity.getUserId() == null
                || identity.getVersion() != UserIdentitySnapshot.FORMAT_VERSION) {
            return IdentityDecision.revoked(ErrorCode.SESSION_REVOKED, "身份快照缺失或版本不受支持");
        }
        if (!identity.isEnabled()) {
            return IdentityDecision.revoked(ErrorCode.SESSION_ACCOUNT_DISABLED, "账号已停用");
        }
        if (!identity.acceptsTokenIssuedAt(tokenIatEpochSecond)) {
            return IdentityDecision.revoked(ErrorCode.SESSION_REVOKED, "会话已被撤销");
        }
        return IdentityDecision.allowed(identity);
    }

    /**
     * 判定身份所属的租户当前是否可用
     *
     * @param claimedTenantId Token 中声明的租户：须与快照一致（账号不会跨租户迁移，不一致即身份失效）
     * @param identity        已通过会话校验的身份快照
     * @param tenantJson      租户状态 JSON（按 claimedTenantId 读取）
     * @param nowEpochSecond  当前时间（epoch 秒）
     * @return 租户不可用或状态缺失时为拒绝判定；可用时原样放行
     */
    public static IdentityDecision evaluateTenant(Long claimedTenantId, UserIdentitySnapshot identity,
                                                  String tenantJson, long nowEpochSecond) {
        long tenantId = claimedTenantId != null ? claimedTenantId : PLATFORM_TENANT_ID;
        if (identity.getTenantId() == null || identity.getTenantId() != tenantId) {
            return IdentityDecision.revoked(ErrorCode.SESSION_REVOKED, "Token 中的租户与身份快照不一致");
        }
        if (tenantId == PLATFORM_TENANT_ID) {
            return IdentityDecision.allowed(identity);
        }
        IdentityDecision rejected = checkTenant(tenantId, tenantJson, nowEpochSecond);
        return rejected != null ? rejected : IdentityDecision.allowed(identity);
    }

    /**
     * 仅校验租户状态（API Token 路径使用；登录时以数据库为准，不走这里）
     *
     * @param tenantId       租户 ID；平台租户恒为可用
     * @param tenantJson     租户状态 JSON；缺失按"需重新登录"处理
     * @param nowEpochSecond 当前时间（epoch 秒）
     * @return 可用返回 null，否则为拒绝判定
     */
    public static IdentityDecision checkTenant(Long tenantId, String tenantJson, long nowEpochSecond) {
        if (tenantId == null || tenantId == PLATFORM_TENANT_ID) {
            return null;
        }
        TenantState tenant = StringUtils.hasText(tenantJson)
                ? IdentitySnapshotCodec.read(tenantJson, TenantState.class) : null;
        if (tenant == null) {
            return IdentityDecision.revoked(ErrorCode.SESSION_REVOKED, "租户状态缺失");
        }
        if (!tenant.isEnabled()) {
            return IdentityDecision.revoked(ErrorCode.TENANT_DISABLED, "租户已停用");
        }
        if (!tenant.isUsableAt(nowEpochSecond)) {
            return IdentityDecision.revoked(ErrorCode.TENANT_EXPIRED, "租户已到期");
        }
        return null;
    }
}
