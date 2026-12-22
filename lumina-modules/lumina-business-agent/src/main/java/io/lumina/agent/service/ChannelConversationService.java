package io.lumina.agent.service;

import io.lumina.agent.channel.InboundMessage;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;

/**
 * IM 会话 ↔ Lumina 会话映射服务
 *
 * <p>必须在已设置 {@code BaseContext} 的线程上调用：创建会话、校验会话属主都以当前上下文为准。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface ChannelConversationService {

    /**
     * @param conversationUuid Lumina 会话 UUID
     * @param fresh            是否本次新建的一轮对话
     */
    record Round(String conversationUuid, boolean fresh) {
    }

    /**
     * 解析当前一轮对话：映射存在且未超时且当前身份可访问就续用，否则新开一轮
     */
    Round resolve(InboundChannelDO channel, InboundMessage message);

    /** 本轮已处理一条消息：计数 +1、刷新活跃时间 */
    void markActive(String conversationUuid);

    /** 新开一轮（删除映射，下一条消息新建会话） */
    void reset(InboundChannelDO channel, InboundMessage message);

    /** 绑定 / 解绑后该发送者在所有会话的映射作废（会话属主变了） */
    void dropAll(InboundChannelDO channel, String platformUserId);
}
