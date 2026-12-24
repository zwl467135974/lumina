package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.lumina.agent.infrastructure.entity.ConversationDO;
import io.lumina.agent.infrastructure.entity.MessageDO;
import io.lumina.agent.infrastructure.mapper.ConversationMapper;
import io.lumina.agent.infrastructure.mapper.MessageMapper;
import io.lumina.agent.manager.MemoryManager;
import io.lumina.agent.service.ConversationService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.PageResult;
import io.lumina.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 会话服务实现
 *
 * @author Lumina Team
 * @since 1.1.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationServiceImpl implements ConversationService {

    private final ConversationMapper conversationMapper;
    private final MessageMapper messageMapper;

    @Autowired(required = false)
    private MemoryManager memoryManager;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ConversationDO createConversation(Long agentId, String title) {
        Long tenantId = BaseContext.getTenantId();
        Long userId = BaseContext.getUserId();

        ConversationDO conv = new ConversationDO();
        conv.setConversationUuid(UUID.randomUUID().toString().replace("-", ""));
        conv.setAgentId(agentId);
        conv.setTenantId(tenantId != null ? tenantId : 0L);
        conv.setUserId(userId);
        conv.setTitle(title);
        conv.setMessageCount(0);
        conv.setStatus(1);

        conversationMapper.insert(conv);
        log.info("创建会话: uuid={}, agentId={}, tenantId={}", conv.getConversationUuid(), agentId, tenantId);
        return conv;
    }

    @Override
    public PageResult<ConversationDO> listConversations(Long agentId, Integer pageNum, Integer pageSize) {
        Long tenantId = BaseContext.getTenantId();
        Long userId = BaseContext.getUserId();

        LambdaQueryWrapper<ConversationDO> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ConversationDO::getTenantId, tenantId != null ? tenantId : 0L);
        if (agentId != null) {
            wrapper.eq(ConversationDO::getAgentId, agentId);
        }
        // 属主隔离：非管理员只看自己的会话；无登录用户的非管理员上下文没有可见会话
        if (!canAccessAllConversations()) {
            if (userId == null) {
                return PageResult.of(List.of(), 0L, pageNum, pageSize);
            }
            wrapper.eq(ConversationDO::getUserId, userId);
        }
        wrapper.orderByDesc(ConversationDO::getUpdateTime);

        Page<ConversationDO> page = new Page<>(pageNum, pageSize);
        Page<ConversationDO> result = conversationMapper.selectPage(page, wrapper);

        PageResult<ConversationDO> pageResult = new PageResult<>();
        pageResult.setList(result.getRecords());
        pageResult.setTotal(result.getTotal());
        pageResult.setPageNum(pageNum);
        pageResult.setPageSize(pageSize);
        pageResult.setPages((int) result.getPages());
        return pageResult;
    }

    @Override
    public ConversationDO getByUuid(String uuid) {
        LambdaQueryWrapper<ConversationDO> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ConversationDO::getConversationUuid, uuid);
        ConversationDO conv = conversationMapper.selectOne(wrapper);
        if (conv == null) {
            throw new BusinessException(ErrorCode.CONVERSATION_NOT_FOUND, "会话不存在: " + uuid);
        }
        Long currentTenantId = BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
        if (!currentTenantId.equals(conv.getTenantId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (!canAccessConversation(conv)) {
            log.warn("会话访问被拒绝（非属主且非管理员）: uuid={}, userId={}, ownerId={}",
                    uuid, BaseContext.getUserId(), conv.getUserId());
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return conv;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteByUuid(String uuid) {
        ConversationDO conv = getByUuid(uuid);
        conversationMapper.deleteById(conv.getConversationId());

        messageMapper.delete(new LambdaQueryWrapper<MessageDO>()
                .eq(MessageDO::getConversationId, conv.getConversationId()));

        if (memoryManager != null) {
            memoryManager.clearMemories(uuid);
        }
        log.info("删除会话: uuid={}", uuid);
    }

    @Override
    public void incrementMessageCount(String uuid, int delta) {
        LambdaUpdateWrapper<ConversationDO> update = new LambdaUpdateWrapper<>();
        update.eq(ConversationDO::getConversationUuid, uuid)
                .setSql("message_count = message_count + " + delta);
        conversationMapper.update(null, update);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MessageDO saveMessage(String conversationUuid, String role, String content,
                                 Integer tokenCount, Long durationMs) {
        return saveMessage(conversationUuid, role, content, tokenCount, durationMs, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public MessageDO saveMessage(String conversationUuid, String role, String content,
                                 Integer tokenCount, Long durationMs, String fileIds) {
        ConversationDO conv = getByUuid(conversationUuid);

        MessageDO msg = new MessageDO();
        msg.setConversationId(conv.getConversationId());
        msg.setRole(role);
        msg.setContent(content);
        msg.setTokenCount(tokenCount != null ? tokenCount : 0);
        msg.setDurationMs(durationMs);
        msg.setFileIds(fileIds);

        messageMapper.insert(msg);
        return msg;
    }

    @Override
    public PageResult<MessageDO> listMessages(String conversationUuid, Integer pageNum, Integer pageSize) {
        ConversationDO conv = getByUuid(conversationUuid);

        LambdaQueryWrapper<MessageDO> wrapper = new LambdaQueryWrapper<>();
        // create_time 只到秒：同一秒内的消息按 message_id 定序，否则先后是随机的
        wrapper.eq(MessageDO::getConversationId, conv.getConversationId())
                .orderByAsc(MessageDO::getCreateTime)
                .orderByAsc(MessageDO::getMessageId);

        Page<MessageDO> page = new Page<>(pageNum, pageSize);
        Page<MessageDO> result = messageMapper.selectPage(page, wrapper);

        PageResult<MessageDO> pageResult = new PageResult<>();
        pageResult.setList(result.getRecords());
        pageResult.setTotal(result.getTotal());
        pageResult.setPageNum(pageNum);
        pageResult.setPageSize(pageSize);
        pageResult.setPages((int) result.getPages());
        return pageResult;
    }

    // ==================== 属主校验 ====================

    /**
     * 判断当前调用方是否可访问指定会话
     *
     * <p>超级管理员与租户管理员可访问租户内全部会话；其余调用方仅可访问自己创建的会话。
     * 无登录用户的系统上下文（触发器、后台作业）仅可访问无属主的会话。
     * 租户校验在此之前已完成，本方法只负责租户内的属主维度。
     *
     * @param conv 目标会话
     * @return true=可访问
     */
    private boolean canAccessConversation(ConversationDO conv) {
        if (canAccessAllConversations()) {
            return true;
        }
        Long userId = BaseContext.getUserId();
        if (userId == null) {
            return conv.getUserId() == null;
        }
        return userId.equals(conv.getUserId());
    }

    /**
     * 判断当前调用方是否可查看租户内全部会话（超级管理员或租户管理员）
     *
     * @return true=可查看全部
     */
    private boolean canAccessAllConversations() {
        return BaseContext.isSuperAdmin() || BaseContext.isTenantAdmin();
    }
}
