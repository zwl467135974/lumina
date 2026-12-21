package io.lumina.common.identity;

import io.lumina.common.core.ErrorCode;
import lombok.Getter;

/**
 * 一次认证判定的结果
 *
 * <p>{@link #ALLOWED}：放行，身份以快照为准；{@link #REVOKED}：会话、账号或租户已失效，
 * 拒绝并要求重新登录（401/403）；{@link #UNAVAILABLE}：撤销状态存储不可读且配置为 fail-closed，
 * 拒绝并返回 503——无法确认会话是否已被撤销时不能放行，也不能让前端误以为登录失效而跳转登录页。
 *
 * <p>{@link #degraded} 为 true 表示放行但未能校验撤销状态（fail-open 降级），此时 {@link #identity}
 * 为 null，调用方只能使用 JWT 自带的 claims。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Getter
public final class IdentityDecision {

    public enum Status {
        ALLOWED,
        REVOKED,
        UNAVAILABLE
    }

    private final Status status;

    private final boolean degraded;

    private final UserIdentitySnapshot identity;

    private final ErrorCode errorCode;

    private final String reason;

    private IdentityDecision(Status status, boolean degraded, UserIdentitySnapshot identity,
                             ErrorCode errorCode, String reason) {
        this.status = status;
        this.degraded = degraded;
        this.identity = identity;
        this.errorCode = errorCode;
        this.reason = reason;
    }

    public static IdentityDecision allowed(UserIdentitySnapshot identity) {
        return new IdentityDecision(Status.ALLOWED, false, identity, null, "ok");
    }

    public static IdentityDecision degraded(String reason) {
        return new IdentityDecision(Status.ALLOWED, true, null, null, reason);
    }

    public static IdentityDecision revoked(ErrorCode errorCode, String reason) {
        return new IdentityDecision(Status.REVOKED, false, null, errorCode, reason);
    }

    public static IdentityDecision unavailable(String reason) {
        return new IdentityDecision(Status.UNAVAILABLE, false, null, ErrorCode.SERVICE_UNAVAILABLE, reason);
    }

    public boolean isAllowed() {
        return status == Status.ALLOWED;
    }

    public boolean isRevoked() {
        return status == Status.REVOKED;
    }

    public boolean isUnavailable() {
        return status == Status.UNAVAILABLE;
    }
}
