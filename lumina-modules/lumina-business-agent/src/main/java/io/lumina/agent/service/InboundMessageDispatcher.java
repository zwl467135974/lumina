package io.lumina.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import io.lumina.agent.channel.InboundChannel;
import io.lumina.agent.channel.InboundMessage;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;

import java.util.List;

/**
 * IM 入站消息调度器
 *
 * <p>回调线程只做去重与入队并立即返回（平台要求秒级应答）；解析身份、会话映射、转 Agent 执行、
 * 回复都在通道线程池上完成。同一发送者的消息按到达顺序串行处理。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface InboundMessageDispatcher {

    /**
     * 受理一批已验签的消息
     *
     * @param secrets 通道平台凭据（解密后的 JSON，仅用于回复）
     */
    void dispatch(InboundChannelDO channel, InboundChannel adapter, JsonNode secrets, List<InboundMessage> messages);
}
