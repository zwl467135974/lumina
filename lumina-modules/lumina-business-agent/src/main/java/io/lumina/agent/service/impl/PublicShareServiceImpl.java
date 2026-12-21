package io.lumina.agent.service.impl;

import io.lumina.agent.api.dto.PublicChatRequestDTO;
import io.lumina.agent.api.vo.PublicShareVO;
import io.lumina.agent.config.AgentShareProperties;
import io.lumina.agent.infrastructure.entity.AgentDO;
import io.lumina.agent.infrastructure.entity.AgentShareDO;
import io.lumina.agent.infrastructure.entity.ConversationDO;
import io.lumina.agent.infrastructure.mapper.AgentMapper;
import io.lumina.agent.infrastructure.mapper.AgentShareMapper;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.ConversationService;
import io.lumina.agent.service.PublicShareService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginContext;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentitySnapshotCodec;
import io.lumina.common.identity.TenantState;
import io.lumina.framework.cache.RedisCacheManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;

/**
 * 公开分享访问服务实现
 *
 * <p>安全约束：
 * <ul>
 *   <li>按 token 查询时跳过租户插件，校验通过后以分享所属租户建立匿名上下文（userId 为空，
 *       角色 PUBLIC、无权限），执行管线的租户隔离/审计/限流全部生效</li>
 *   <li>校验分享启用/未过期、Agent 存在且启用、租户状态未停用/未到期</li>
 *   <li>执行强制 PLAN 会话模式：非只读工具被构造性阻断，不存在匿名审批</li>
 *   <li>只下发给访客 FINAL / ERROR 分片；推理过程、工具结果、RAG 来源、审批卡片一律不下发</li>
 *   <li>会话归属：公开分享创建的匿名会话 userId 为空，只能被同一分享的匿名上下文续聊；
 *       管理台用户的会话（userId 非空）不可被公开端点访问</li>
 *   <li>按 分享 + 访客 IP 每分钟限频（Redis）</li>
 * </ul>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PublicShareServiceImpl implements PublicShareService {

    /** 公开分享的执行模式：只放行可证明只读的工具，非只读调用被构造性阻断 */
    static final String PUBLIC_SESSION_MODE = "PLAN";

    private static final String RATE_KEY_PREFIX = "agent:share:rate:";

    private static final int DEFAULT_RATE_LIMIT_PER_MINUTE = 20;

    private static final int MAX_TITLE_CHARS = 30;

    private final AgentShareMapper agentShareMapper;

    private final AgentMapper agentMapper;

    private final AgentService agentService;

    private final ConversationService conversationService;

    private final RedisCacheManager redisCacheManager;

    private final AgentShareProperties shareProperties;

    @Override
    public PublicShareVO getPublicInfo(String token) {
        AgentShareDO share = requireUsableShare(token);
        LoginContext previous = BaseContext.current();
        BaseContext.setCurrent(publicContext(share));
        try {
            AgentDO agent = requireUsableAgent(share);
            PublicShareVO vo = new PublicShareVO();
            vo.setName(share.getName());
            vo.setWelcomeMessage(share.getWelcomeMessage());
            vo.setAgentName(agent.getAgentName());
            vo.setAgentDescription(agent.getDescription());
            return vo;
        } finally {
            BaseContext.setCurrent(previous);
        }
    }

    @Override
    public PublicShareChatResult chat(String token, PublicChatRequestDTO request, String clientIp) {
        String message = request != null && request.getMessage() != null ? request.getMessage().trim() : "";
        if (message.isEmpty()) {
            throw new BusinessException(ErrorCode.AGENT_TASK_EMPTY);
        }
        AgentShareDO share = requireUsableShare(token);
        checkRateLimit(share, clientIp);

        LoginContext previous = BaseContext.current();
        BaseContext.setCurrent(publicContext(share));
        boolean handoff = false;
        try {
            requireUsableAgent(share);
            String conversationId = resolveConversation(share, request.getConversationId(), message);
            // 同步触发校验并组装流（限流/预算/注入检测等在调用时同步执行，业务异常交 EventStreamExceptionResolver）
            Flux<StreamChunk> chunks = agentService.executeAgentStream(
                            share.getAgentId(), message, conversationId, PUBLIC_SESSION_MODE)
                    // 只下发给匿名访客最终回答与错误，推理/工具结果/RAG 来源/审批卡片全部过滤
                    .filter(chunk -> StreamEventType.FINAL.equals(chunk.type())
                            || StreamEventType.ERROR.equals(chunk.type()));
            handoff = true;
            return new PublicShareChatResult(conversationId, chunks);
        } finally {
            // 成功交棒时保留匿名上下文供同一请求线程上的 Flux 订阅捕获（请求结束由拦截器清理）
            if (!handoff) {
                BaseContext.setCurrent(previous);
            }
        }
    }

    /**
     * 校验分享可用：存在、启用、未过期、租户未停用/未到期
     */
    private AgentShareDO requireUsableShare(String token) {
        if (!StringUtils.hasText(token) || token.length() > 64) {
            throw new BusinessException(ErrorCode.AGENT_SHARE_NOT_FOUND);
        }
        AgentShareDO share = agentShareMapper.selectByTokenIgnoreTenant(token.trim());
        if (share == null) {
            throw new BusinessException(ErrorCode.AGENT_SHARE_NOT_FOUND);
        }
        if (share.getEnabled() == null || share.getEnabled() != 1) {
            throw new BusinessException(ErrorCode.AGENT_SHARE_UNAVAILABLE);
        }
        if (share.getExpiresAt() != null && LocalDateTime.now().isAfter(share.getExpiresAt())) {
            throw new BusinessException(ErrorCode.AGENT_SHARE_EXPIRED);
        }
        TenantState tenantState = IdentitySnapshotCodec.read(
                redisCacheManager.getTenantState(share.getTenantId()), TenantState.class);
        if (tenantState != null && !tenantState.isUsableAt(Instant.now().getEpochSecond())) {
            throw new BusinessException(ErrorCode.AGENT_SHARE_UNAVAILABLE);
        }
        return share;
    }

    /**
     * 在当前（分享所属租户）上下文中校验 Agent 存在且启用
     */
    private AgentDO requireUsableAgent(AgentShareDO share) {
        AgentDO agent = agentMapper.selectById(share.getAgentId());
        if (agent == null || !share.getTenantId().equals(agent.getTenantId())
                || agent.getStatus() == null || agent.getStatus() != 1
                // D5：只有 ACTIVE 生命周期的 Agent 可被公开分享
                || (agent.getLifecycleStatus() != null && !"ACTIVE".equals(agent.getLifecycleStatus()))) {
            throw new BusinessException(ErrorCode.AGENT_SHARE_UNAVAILABLE);
        }
        return agent;
    }

    /**
     * 解析/创建匿名会话：公开端点只能续聊属于该 Agent 的匿名会话
     */
    private String resolveConversation(AgentShareDO share, String requestedConversationId, String message) {
        if (StringUtils.hasText(requestedConversationId)) {
            ConversationDO conv = conversationService.getByUuid(requestedConversationId.trim());
            if (!share.getAgentId().equals(conv.getAgentId())) {
                throw new BusinessException(ErrorCode.CONVERSATION_AGENT_MISMATCH);
            }
            if (conv.getUserId() != null) {
                throw new BusinessException(ErrorCode.FORBIDDEN);
            }
            return conv.getConversationUuid();
        }
        String title = message.length() > MAX_TITLE_CHARS ? message.substring(0, MAX_TITLE_CHARS) : message;
        ConversationDO conv = conversationService.createConversation(share.getAgentId(), title);
        return conv.getConversationUuid();
    }

    private void checkRateLimit(AgentShareDO share, String clientIp) {
        int limit = shareProperties.getRateLimitPerMinute() > 0
                ? shareProperties.getRateLimitPerMinute() : DEFAULT_RATE_LIMIT_PER_MINUTE;
        String key = RATE_KEY_PREFIX + share.getId() + ":" + (StringUtils.hasText(clientIp) ? clientIp : "unknown");
        long count = redisCacheManager.incrementAndGetWithExpire(key, Duration.ofMinutes(1));
        if (count > limit) {
            log.warn("公开分享触发限频: shareId={}, ip={}, count={}, limit={}",
                    share.getId(), clientIp, count, limit);
            throw new BusinessException(ErrorCode.AGENT_SHARE_RATE_LIMITED);
        }
    }

    /**
     * 匿名上下文：所属租户 + 无用户身份 + PUBLIC 角色（非管理员，不具备任何管理权限）
     */
    private LoginContext publicContext(AgentShareDO share) {
        return new LoginContext(share.getTenantId(), null, "public-share#" + share.getId(),
                new String[]{"PUBLIC"}, new String[0]);
    }
}
