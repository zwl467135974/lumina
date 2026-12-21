package io.lumina.common.identity;

import lombok.Data;

import java.io.Serializable;

/**
 * 租户状态缓存
 *
 * <p>租户被停用或到期后，其下所有用户的会话应立即失效。用户数量可能很大，逐个刷新身份快照
 * 不现实，所以租户状态单独存一个键（{@link IdentityCacheKeys#tenantState(Long)}），
 * 认证时与身份快照一起读取。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class TenantState implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long tenantId;

    /** 是否启用 */
    private boolean enabled;

    /** 到期时间（epoch 秒），null 表示永久有效 */
    private Long expireTime;

    /**
     * 在给定时刻租户是否可用（启用且未到期）
     *
     * @param epochSecond 当前时间（epoch 秒）
     */
    public boolean isUsableAt(long epochSecond) {
        return enabled && (expireTime == null || epochSecond < expireTime);
    }
}
