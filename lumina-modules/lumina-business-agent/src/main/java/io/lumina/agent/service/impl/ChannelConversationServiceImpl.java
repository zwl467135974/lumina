package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import io.lumina.agent.channel.InboundMessage;
import io.lumina.agent.infrastructure.entity.ChannelConversationDO;
import io.lumina.agent.infrastructure.entity.ConversationDO;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.agent.infrastructure.mapper.ChannelConversationMapper;
import io.lumina.agent.service.ChannelConversationService;
import io.lumina.agent.service.ConversationService;
import io.lumina.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * IM 会话 ↔ Lumina 会话映射服务实现
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChannelConversationServiceImpl implements ChannelConversationService {

    private static final int MAX_TITLE_CHARS = 30;

    private final ChannelConversationMapper conversationMapper;

    private final ConversationService conversationService;

    @Override
    public Round resolve(InboundChannelDO channel, InboundMessage message) {
        LocalDateTime now = LocalDateTime.now();
        ChannelConversationDO mapping = select(channel, message);
        if (mapping != null) {
            LocalDateTime lastActive = mapping.getLastActiveAt() == null ? mapping.getCreateTime() : mapping.getLastActiveAt();
            boolean expired = lastActive != null && lastActive.plusMinutes(timeoutMinutes(channel)).isBefore(now);
            // 属主变了（绑定 / 解绑 / 管理员代理解绑）之后旧会话对当前身份不可访问：按新身份新开一轮
            if (!expired && accessible(mapping.getConversationUuid())) {
                return new Round(mapping.getConversationUuid(), false);
            }
            conversationMapper.deleteById(mapping.getId());
        }

        String text = message.text();
        ConversationDO conversation = conversationService.createConversation(channel.getAgentId(),
                text.length() > MAX_TITLE_CHARS ? text.substring(0, MAX_TITLE_CHARS) : text);
        ChannelConversationDO created = new ChannelConversationDO();
        created.setTenantId(channel.getTenantId());
        created.setChannelId(channel.getId());
        created.setPlatformChatId(message.chatId() == null ? "" : message.chatId());
        created.setPlatformUserId(message.platformUserId());
        created.setConversationUuid(conversation.getConversationUuid());
        created.setMessageCount(0);
        created.setLastActiveAt(now);
        try {
            conversationMapper.insert(created);
        } catch (DuplicateKeyException e) {
            // 同一发送者的首轮消息并发到达：以已落库的映射为准，自己刚建的会话作废
            ChannelConversationDO existing = select(channel, message);
            if (existing != null && accessible(existing.getConversationUuid())) {
                return new Round(existing.getConversationUuid(), false);
            }
            throw e;
        }
        return new Round(conversation.getConversationUuid(), true);
    }

    @Override
    public void markActive(String conversationUuid) {
        conversationMapper.update(null, new LambdaUpdateWrapper<ChannelConversationDO>()
                .eq(ChannelConversationDO::getConversationUuid, conversationUuid)
                .setSql("message_count = message_count + 1")
                .set(ChannelConversationDO::getLastActiveAt, LocalDateTime.now()));
    }

    @Override
    public void reset(InboundChannelDO channel, InboundMessage message) {
        ChannelConversationDO mapping = select(channel, message);
        if (mapping != null) {
            conversationMapper.deleteById(mapping.getId());
        }
    }

    @Override
    public void dropAll(InboundChannelDO channel, String platformUserId) {
        conversationMapper.delete(new LambdaQueryWrapper<ChannelConversationDO>()
                .eq(ChannelConversationDO::getTenantId, channel.getTenantId())
                .eq(ChannelConversationDO::getChannelId, channel.getId())
                .eq(ChannelConversationDO::getPlatformUserId, platformUserId));
    }

    private ChannelConversationDO select(InboundChannelDO channel, InboundMessage message) {
        return conversationMapper.selectMapping(channel.getTenantId(), channel.getId(),
                message.chatId() == null ? "" : message.chatId(), message.platformUserId());
    }

    /** 当前身份能否访问该会话（属主或管理员）：复用会话服务的属主校验 */
    private boolean accessible(String conversationUuid) {
        try {
            conversationService.getByUuid(conversationUuid);
            return true;
        } catch (BusinessException e) {
            return false;
        }
    }

    private static int timeoutMinutes(InboundChannelDO channel) {
        return channel.getSessionTimeoutMinutes() != null && channel.getSessionTimeoutMinutes() > 0
                ? channel.getSessionTimeoutMinutes() : 30;
    }
}
