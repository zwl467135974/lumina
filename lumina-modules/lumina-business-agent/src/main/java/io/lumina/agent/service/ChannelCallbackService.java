package io.lumina.agent.service;

import io.lumina.agent.channel.ChannelCallback;
import io.lumina.agent.channel.ChannelResponse;

/**
 * IM 平台回调入口服务
 *
 * <p>校验顺序有意为之（与 Webhook 入站触发一致）：
 * <ol>
 *   <li>类型 → 适配器；回调标识 → 通道。未知的直接 404，不做任何后续工作</li>
 *   <li>验签 / 解密（适配器 parse）——只有持有凭据的平台能通过，失败 401</li>
 *   <li>启用状态与租户可用性——放在验签之后，不向未认证方披露通道状态</li>
 *   <li>握手验证直接应答；用户消息去重后入队，立即应答平台</li>
 * </ol>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface ChannelCallbackService {

    /**
     * @throws io.lumina.common.exception.BusinessException 通道不存在 / 回调校验失败 / 通道已停用
     */
    ChannelResponse handle(String channelType, String callbackToken, ChannelCallback callback);
}
