package io.lumina.agent.service;

import io.lumina.agent.api.vo.ChannelBindCodeVO;
import io.lumina.agent.api.vo.ChannelIdentityVO;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.common.core.LoginContext;

import java.util.List;

/**
 * IM 用户 ↔ Lumina 账号绑定服务
 *
 * <p>绑定码流程：用户在 Lumina 里为自己签发一次性绑定码（只存 Redis，10 分钟有效）→ 在 IM 里把
 * {@code 绑定 XXXX-XXXX} 发给机器人 → 机器人以通道租户的匿名上下文校验并落库 → 后续消息以该账号身份执行。
 * 绑定码只对签发它的用户有效，管理员不能替别人绑定。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface ChannelBindingService {

    enum BindOutcome {
        BOUND,
        INVALID,
        LOCKED
    }

    /**
     * @param context           已绑定且可用时的执行身份；未绑定或不可用时为 null
     * @param unavailableReason 已绑定但账号不可用的原因（给用户看的提示）
     */
    record Resolved(LoginContext context, String unavailableReason) {

        public static final Resolved UNBOUND = new Resolved(null, null);

        public boolean bound() {
            return context != null;
        }
    }

    // ==================== 管理台 / 用户自助 ====================

    List<ChannelIdentityVO> listMine();

    void unbindMine(Long identityId);

    /** 为当前登录用户签发绑定码 */
    ChannelBindCodeVO issueBindCode(Long channelId);

    // ==================== IM 消息链路（通道租户的匿名上下文）====================

    /**
     * 消费绑定码并落库
     */
    BindOutcome bind(InboundChannelDO channel, String code, String platformUserId, String platformUserName);

    /**
     * 解析发送者的执行身份
     */
    Resolved resolve(InboundChannelDO channel, String platformUserId);

    /** 发送者在 IM 里发"解绑" */
    void unbind(InboundChannelDO channel, String platformUserId);

    /** 刷新最近活跃时间（尽力而为，失败不影响主流程） */
    void touchLastSeen(InboundChannelDO channel, String platformUserId);
}
