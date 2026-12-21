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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PublicShareServiceImpl 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class PublicShareServiceImplTest {

    @Mock
    private AgentShareMapper agentShareMapper;

    @Mock
    private AgentMapper agentMapper;

    @Mock
    private AgentService agentService;

    @Mock
    private ConversationService conversationService;

    @Mock
    private RedisCacheManager redisCacheManager;

    private AgentShareProperties properties;

    private PublicShareServiceImpl service;

    private final String token = "tok-abc";

    @BeforeEach
    void setUp() {
        properties = new AgentShareProperties();
        service = new PublicShareServiceImpl(agentShareMapper, agentMapper, agentService,
                conversationService, redisCacheManager, properties);
        lenient().when(redisCacheManager.incrementAndGetWithExpire(anyString(), any(Duration.class))).thenReturn(1L);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private AgentShareDO share() {
        AgentShareDO share = new AgentShareDO();
        share.setId(3L);
        share.setAgentId(10L);
        share.setTenantId(2L);
        share.setShareToken(token);
        share.setName("官网客服");
        share.setWelcomeMessage("欢迎");
        share.setEnabled(1);
        return share;
    }

    private AgentDO agent() {
        AgentDO agent = new AgentDO();
        agent.setAgentId(10L);
        agent.setTenantId(2L);
        agent.setAgentName("客服助手");
        agent.setDescription("7x24 客服");
        agent.setStatus(1);
        return agent;
    }

    private void stubValidShare() {
        when(agentShareMapper.selectByTokenIgnoreTenant(token)).thenReturn(share());
        when(agentMapper.selectById(10L)).thenReturn(agent());
    }

    @Test
    void getPublicInfoReturnsDisplayFieldsAndRestoresContext() {
        stubValidShare();
        LoginContext outer = new LoginContext(99L, 5L, "outer", null, null);
        BaseContext.setCurrent(outer);

        PublicShareVO vo = service.getPublicInfo(token);

        assertThat(vo.getName()).isEqualTo("官网客服");
        assertThat(vo.getWelcomeMessage()).isEqualTo("欢迎");
        assertThat(vo.getAgentName()).isEqualTo("客服助手");
        assertThat(vo.getAgentDescription()).isEqualTo("7x24 客服");
        // 请求结束后上下文恢复
        assertThat(BaseContext.current()).isSameAs(outer);
    }

    @Test
    void unknownTokenIsNotFound() {
        when(agentShareMapper.selectByTokenIgnoreTenant("missing")).thenReturn(null);

        assertThatThrownBy(() -> service.getPublicInfo("missing"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_SHARE_NOT_FOUND);
    }

    @Test
    void blankOrOversizedTokenIsNotFound() {
        assertThatThrownBy(() -> service.getPublicInfo(" "))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_SHARE_NOT_FOUND);
        assertThatThrownBy(() -> service.getPublicInfo("x".repeat(65)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_SHARE_NOT_FOUND);
    }

    @Test
    void disabledShareIsUnavailable() {
        AgentShareDO share = share();
        share.setEnabled(0);
        when(agentShareMapper.selectByTokenIgnoreTenant(token)).thenReturn(share);

        assertThatThrownBy(() -> service.getPublicInfo(token))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_SHARE_UNAVAILABLE);
    }

    @Test
    void expiredShareIsExpired() {
        AgentShareDO share = share();
        share.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(agentShareMapper.selectByTokenIgnoreTenant(token)).thenReturn(share);

        assertThatThrownBy(() -> service.getPublicInfo(token))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_SHARE_EXPIRED);
    }

    @Test
    void disabledTenantMakesShareUnavailable() {
        when(agentShareMapper.selectByTokenIgnoreTenant(token)).thenReturn(share());
        TenantState state = new TenantState();
        state.setTenantId(2L);
        state.setEnabled(false);
        when(redisCacheManager.getTenantState(2L)).thenReturn(IdentitySnapshotCodec.write(state));

        assertThatThrownBy(() -> service.getPublicInfo(token))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_SHARE_UNAVAILABLE);
    }

    @Test
    void inactiveAgentMakesShareUnavailable() {
        when(agentShareMapper.selectByTokenIgnoreTenant(token)).thenReturn(share());
        AgentDO agent = agent();
        agent.setStatus(0);
        when(agentMapper.selectById(10L)).thenReturn(agent);

        assertThatThrownBy(() -> service.getPublicInfo(token))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_SHARE_UNAVAILABLE);
    }

    @Test
    void chatRateLimitedWhenQuotaExceeded() {
        when(agentShareMapper.selectByTokenIgnoreTenant(token)).thenReturn(share());
        when(redisCacheManager.incrementAndGetWithExpire(anyString(), any(Duration.class))).thenReturn(21L);
        PublicChatRequestDTO request = new PublicChatRequestDTO();
        request.setMessage("你好");

        assertThatThrownBy(() -> service.chat(token, request, "1.2.3.4"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_SHARE_RATE_LIMITED);
        verify(agentService, never()).executeAgentStream(anyLong(), anyString(), any(), any());
    }

    @Test
    void chatRejectsBlankMessage() {
        PublicChatRequestDTO request = new PublicChatRequestDTO();
        request.setMessage("   ");

        assertThatThrownBy(() -> service.chat(token, request, "1.2.3.4"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_TASK_EMPTY);
    }

    @Test
    void chatCreatesAnonymousConversationRunsInPlanModeAndFiltersChunks() {
        stubValidShare();
        ConversationDO conv = new ConversationDO();
        conv.setConversationUuid("conv-1");
        conv.setAgentId(10L);
        conv.setTenantId(2L);
        when(conversationService.createConversation(eq(10L), anyString())).thenReturn(conv);
        AtomicReference<LoginContext> capturedCtx = new AtomicReference<>();
        when(agentService.executeAgentStream(eq(10L), eq("你好"), eq("conv-1"), eq("PLAN")))
                .thenAnswer(invocation -> {
                    capturedCtx.set(BaseContext.current());
                    return Flux.just(
                            new StreamChunk(StreamEventType.REASONING_CHUNK, "内部推理", false),
                            new StreamChunk(StreamEventType.TOOL_RESULT, "工具输出", false),
                            new StreamChunk(StreamEventType.RAG_SOURCES, "[]", false),
                            new StreamChunk(StreamEventType.FINAL, "你好，我是助手", true),
                            new StreamChunk(StreamEventType.ERROR, "末尾错误", true));
                });
        PublicChatRequestDTO request = new PublicChatRequestDTO();
        request.setMessage(" 你好 ");

        PublicShareService.PublicShareChatResult result = service.chat(token, request, "1.2.3.4");
        List<StreamChunk> chunks = result.chunks().collectList().block();

        assertThat(result.conversationId()).isEqualTo("conv-1");
        assertThat(chunks).extracting(StreamChunk::type).containsExactly("FINAL", "ERROR");
        // 执行管线拿到的匿名上下文：分享所属租户、无用户身份、PUBLIC 角色、无权限
        assertThat(capturedCtx.get().tenantId()).isEqualTo(2L);
        assertThat(capturedCtx.get().userId()).isNull();
        assertThat(capturedCtx.get().username()).isEqualTo("public-share#3");
        assertThat(capturedCtx.get().roles()).containsExactly("PUBLIC");
        assertThat(capturedCtx.get().permissions()).isEmpty();
    }

    @Test
    void chatReusesAnonymousConversationOfSameAgent() {
        stubValidShare();
        ConversationDO conv = new ConversationDO();
        conv.setConversationUuid("conv-old");
        conv.setAgentId(10L);
        conv.setTenantId(2L);
        conv.setUserId(null);
        when(conversationService.getByUuid("conv-old")).thenReturn(conv);
        when(agentService.executeAgentStream(eq(10L), eq("继续"), eq("conv-old"), eq("PLAN")))
                .thenReturn(Flux.just(new StreamChunk(StreamEventType.FINAL, "好的", true)));
        PublicChatRequestDTO request = new PublicChatRequestDTO();
        request.setMessage("继续");
        request.setConversationId("conv-old");

        PublicShareService.PublicShareChatResult result = service.chat(token, request, "1.2.3.4");

        assertThat(result.conversationId()).isEqualTo("conv-old");
        verify(conversationService, never()).createConversation(anyLong(), anyString());
    }

    @Test
    void chatRejectsConversationOfAnotherAgent() {
        stubValidShare();
        ConversationDO conv = new ConversationDO();
        conv.setConversationUuid("conv-other");
        conv.setAgentId(99L);
        conv.setTenantId(2L);
        when(conversationService.getByUuid("conv-other")).thenReturn(conv);
        PublicChatRequestDTO request = new PublicChatRequestDTO();
        request.setMessage("继续");
        request.setConversationId("conv-other");

        assertThatThrownBy(() -> service.chat(token, request, "1.2.3.4"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.CONVERSATION_AGENT_MISMATCH);
    }

    @Test
    void chatRejectsNonAnonymousConversation() {
        stubValidShare();
        ConversationDO conv = new ConversationDO();
        conv.setConversationUuid("conv-user");
        conv.setAgentId(10L);
        conv.setTenantId(2L);
        conv.setUserId(5L);
        when(conversationService.getByUuid("conv-user")).thenReturn(conv);
        PublicChatRequestDTO request = new PublicChatRequestDTO();
        request.setMessage("继续");
        request.setConversationId("conv-user");

        assertThatThrownBy(() -> service.chat(token, request, "1.2.3.4"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test
    void chatRestoresContextWhenValidationFails() {
        when(agentShareMapper.selectByTokenIgnoreTenant(token)).thenReturn(share());
        AgentDO agent = agent();
        agent.setStatus(0);
        when(agentMapper.selectById(10L)).thenReturn(agent);
        LoginContext outer = new LoginContext(99L, 5L, "outer", null, null);
        BaseContext.setCurrent(outer);
        PublicChatRequestDTO request = new PublicChatRequestDTO();
        request.setMessage("你好");

        assertThatThrownBy(() -> service.chat(token, request, "1.2.3.4"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_SHARE_UNAVAILABLE);
        assertThat(BaseContext.current()).isSameAs(outer);
    }
}
