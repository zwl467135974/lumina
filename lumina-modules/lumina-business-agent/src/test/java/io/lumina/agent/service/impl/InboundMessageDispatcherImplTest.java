package io.lumina.agent.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.channel.InboundChannel;
import io.lumina.agent.channel.InboundMessage;
import io.lumina.agent.config.InboundChannelProperties;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.ChannelBindingService;
import io.lumina.agent.service.ChannelConversationService;
import io.lumina.agent.service.impl.InboundMessageDispatcherImpl.Command;
import io.lumina.agent.service.impl.InboundMessageDispatcherImpl.CommandType;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginContext;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.audit.event.AuditEvent;
import io.lumina.framework.cache.RedisCacheManager;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import reactor.core.publisher.Flux;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * InboundMessageDispatcherImpl 单元测试
 *
 * <p>固定住身份闸门（未绑定默认拒绝 / 放开时强制 PLAN / 已绑定以本人身份与通道会话模式执行）、
 * 指令处理、限频只提示一次、只取最终回答分片回复、异常换算成友好提示、上下文用完即清。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InboundMessageDispatcherImplTest {

    private static final JsonNode SECRETS = new ObjectMapper().createObjectNode();

    @Mock
    private RedisCacheManager redisCacheManager;

    @Mock
    private ChannelBindingService bindingService;

    @Mock
    private ChannelConversationService conversationService;

    @Mock
    private AgentService agentService;

    @Mock
    private InboundChannel adapter;

    private InboundChannelProperties properties;

    private ApplicationEventPublisher publisher;

    private InboundMessageDispatcherImpl dispatcher;

    private InboundChannelDO channel;

    private InboundMessage message;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties = new InboundChannelProperties();
        publisher = mock(ApplicationEventPublisher.class);
        ObjectProvider<ApplicationEventPublisher> publishers = mock(ObjectProvider.class);
        when(publishers.getIfAvailable()).thenReturn(publisher);
        dispatcher = new InboundMessageDispatcherImpl(properties, redisCacheManager, bindingService,
                conversationService, agentService, Runnable::run, publishers, mock(ObjectProvider.class));

        channel = new InboundChannelDO();
        channel.setId(5L);
        channel.setTenantId(3L);
        channel.setAgentId(100L);
        channel.setChannelType("DINGTALK");
        channel.setAllowUnbound(0);
        channel.setSessionMode("BUILD");
        channel.setWelcomeMessage("");
        message = new InboundMessage("msg-1", "staff-1", "张三", "cid-1", false, "你好", Instant.now(),
                "https://oapi.dingtalk.com/robot/sendBySession?session=x");
        when(adapter.type()).thenReturn("DINGTALK");
        when(adapter.maxMessageChars()).thenReturn(1000);
        when(bindingService.resolve(any(), anyString())).thenReturn(ChannelBindingService.Resolved.UNBOUND);
        when(conversationService.resolve(any(), any()))
                .thenReturn(new ChannelConversationService.Round("conv-1", false));
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    // ==================== 身份闸门 ====================

    @Test
    void unboundSenderIsRefusedWithBindingInstructionsUnlessTheChannelAllowsAnonymous() {
        dispatcher.process(channel, adapter, SECRETS, message);

        assertThat(sentTexts()).singleElement().asString().contains("绑定 XXXX-XXXX").contains("IM 账号绑定");
        verifyNoInteractions(agentService);
        assertThat(BaseContext.current()).isNull();
    }

    @Test
    void unboundSenderRunsTheAgentInPlanModeWhenAnonymousIsAllowed() {
        channel.setAllowUnbound(1);
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString()))
                .thenReturn(Flux.just(new StreamChunk("FINAL", "回答", true)));

        dispatcher.process(channel, adapter, SECRETS, message);

        verify(agentService).executeAgentStream(100L, "你好", "conv-1", "PLAN");
        assertThat(sentTexts()).containsExactly("回答");
        verify(conversationService).markActive("conv-1");
    }

    @Test
    void anonymousExecutionSeesTheChannelTenantWithoutAUser() {
        channel.setAllowUnbound(1);
        AtomicReference<LoginContext> seen = new AtomicReference<>();
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString())).thenReturn(Flux.defer(() -> {
            seen.set(BaseContext.current());
            return Flux.empty();
        }));

        dispatcher.process(channel, adapter, SECRETS, message);

        assertThat(seen.get().tenantId()).isEqualTo(3L);
        assertThat(seen.get().userId()).isNull();
        assertThat(seen.get().roles()).containsExactly("PUBLIC");
        assertThat(seen.get().username()).isEqualTo("channel#5:staff-1");
    }

    @Test
    void boundSenderRunsTheAgentUnderOwnIdentityAndTheChannelSessionMode() {
        LoginContext alice = new LoginContext(3L, 42L, "alice", new String[]{"TENANT_USER"}, new String[]{"agent:execute"});
        when(bindingService.resolve(channel, "staff-1")).thenReturn(new ChannelBindingService.Resolved(alice, null));
        AtomicReference<LoginContext> seen = new AtomicReference<>();
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString())).thenReturn(Flux.defer(() -> {
            seen.set(BaseContext.current());
            return Flux.just(new StreamChunk("FINAL", "好的", true));
        }));

        dispatcher.process(channel, adapter, SECRETS, message);

        verify(agentService).executeAgentStream(100L, "你好", "conv-1", "BUILD");
        assertThat(seen.get().userId()).isEqualTo(42L);
        assertThat(seen.get().username()).isEqualTo("alice");
        assertThat(sentTexts()).containsExactly("好的");
    }

    @Test
    void aBoundButDisabledAccountIsRefusedWithoutRunningTheAgent() {
        when(bindingService.resolve(channel, "staff-1"))
                .thenReturn(new ChannelBindingService.Resolved(null, "绑定的 Lumina 账号已停用，请联系管理员"));

        dispatcher.process(channel, adapter, SECRETS, message);

        assertThat(sentTexts()).containsExactly("绑定的 Lumina 账号已停用，请联系管理员");
        verifyNoInteractions(agentService);
    }

    // ==================== 指令 ====================

    @Test
    void commandsAreHandledWithoutTouchingTheAgent() {
        dispatcher.process(channel, adapter, SECRETS, withText("帮助"));
        assertThat(sentTexts()).singleElement().asString().contains("新对话").contains("绑定 XXXX-XXXX");

        when(bindingService.bind(channel, "AB2C-DE3F", "staff-1", "张三"))
                .thenReturn(ChannelBindingService.BindOutcome.BOUND);
        dispatcher.process(channel, adapter, SECRETS, withText("绑定 AB2C-DE3F"));
        when(bindingService.bind(channel, "AB2C-DE3F", "staff-1", "张三"))
                .thenReturn(ChannelBindingService.BindOutcome.INVALID);
        dispatcher.process(channel, adapter, SECRETS, withText("绑定 AB2C-DE3F"));
        when(bindingService.bind(channel, "AB2C-DE3F", "staff-1", "张三"))
                .thenReturn(ChannelBindingService.BindOutcome.LOCKED);
        dispatcher.process(channel, adapter, SECRETS, withText("绑定 AB2C-DE3F"));

        List<String> texts = sentTexts();
        assertThat(texts).hasSize(4);
        assertThat(texts.get(1)).contains("已绑定");
        assertThat(texts.get(2)).contains("无效或已过期");
        assertThat(texts.get(3)).contains("次数过多");
        verifyNoInteractions(agentService);
    }

    @Test
    void unbindAndResetTalkToTheBindingAndConversationServices() {
        dispatcher.process(channel, adapter, SECRETS, withText("解绑。"));
        assertThat(sentTexts()).containsExactly("当前尚未绑定 Lumina 账号。");
        verify(bindingService, never()).unbind(any(), anyString());

        LoginContext alice = new LoginContext(3L, 42L, "alice", new String[0], new String[0]);
        when(bindingService.resolve(channel, "staff-1")).thenReturn(new ChannelBindingService.Resolved(alice, null));
        dispatcher.process(channel, adapter, SECRETS, withText("UNBIND"));
        verify(bindingService).unbind(channel, "staff-1");
        assertThat(sentTexts().get(1)).contains("已解绑");

        dispatcher.process(channel, adapter, SECRETS, withText("新对话"));
        verify(conversationService).reset(eq(channel), argThat(m -> "新对话".equals(m.text())));
        assertThat(sentTexts().get(2)).contains("已开始新的对话");
        verifyNoInteractions(agentService);
    }

    @Test
    void aBoundUsersCommandsAreAuditedUnderTheBoundIdentity() {
        // 解绑这类指令发生在身份解析之后：审计必须归到绑定的人，而不是匿名上下文
        LoginContext alice = new LoginContext(3L, 42L, "alice", new String[]{"TENANT_USER"}, new String[]{"agent:execute"});
        when(bindingService.resolve(channel, "staff-1")).thenReturn(new ChannelBindingService.Resolved(alice, null));

        dispatcher.process(channel, adapter, SECRETS, withText("解绑"));

        ArgumentCaptor<AuditEvent> audit = ArgumentCaptor.forClass(AuditEvent.class);
        verify(publisher).publishEvent(audit.capture());
        assertThat(audit.getValue().getUsername()).isEqualTo("alice");
        assertThat(audit.getValue().getUserId()).isEqualTo(42L);
        assertThat(audit.getValue().isSuccess()).isTrue();
        verify(bindingService).unbind(channel, "staff-1");
    }

    @Test
    void commandParsingToleratesCaseWhitespaceAndTrailingPunctuation() {
        assertThat(Command.parse("绑定 AB2C-DE3F").type()).isEqualTo(CommandType.BIND);
        assertThat(Command.parse("绑定: ab2c-de3f").argument()).isEqualTo("ab2c-de3f");
        assertThat(Command.parse("Bind AB2CDE3F").type()).isEqualTo(CommandType.BIND);
        assertThat(Command.parse(" 解绑 ").type()).isEqualTo(CommandType.UNBIND);
        assertThat(Command.parse("新对话！").type()).isEqualTo(CommandType.RESET);
        assertThat(Command.parse("reset。").type()).isEqualTo(CommandType.RESET);
        assertThat(Command.parse("HELP？").type()).isEqualTo(CommandType.HELP);
        assertThat(Command.parse("?").type()).isEqualTo(CommandType.HELP);

        // 其余一律当普通对话，包括含关键词的句子
        assertThat(Command.parse("帮我解绑一下账号").type()).isEqualTo(CommandType.CHAT);
        assertThat(Command.parse("绑定码在哪里拿").type()).isEqualTo(CommandType.CHAT);
        assertThat(Command.parse("什么是新对话").type()).isEqualTo(CommandType.CHAT);
        assertThat(Command.parse("帮助我写周报").type()).isEqualTo(CommandType.CHAT);
    }

    // ==================== 限频 / 回复 ====================

    @Test
    void rateLimitedMessagesAreDroppedAndTheUserIsToldOnce() {
        channel.setAllowUnbound(1);
        properties.setRateLimitPerMinute(2);
        when(redisCacheManager.incrementAndGetWithExpire(anyString(), any())).thenReturn(1L, 2L, 3L, 4L);

        for (int i = 0; i < 4; i++) {
            dispatcher.process(channel, adapter, SECRETS, withText("消息" + i));
        }

        verify(agentService, times(2)).executeAgentStream(any(), anyString(), anyString(), anyString());
        assertThat(sentTexts()).filteredOn(text -> text.contains("过于频繁")).hasSize(1);
    }

    @Test
    void blankMessagesAreIgnored() {
        dispatcher.process(channel, adapter, SECRETS, withText("   "));

        verifyNoInteractions(agentService);
        verify(bindingService, never()).resolve(any(), anyString());
        verify(conversationService, never()).resolve(any(), any());
        verify(adapter, never()).send(any(), any(), anyString());
    }

    @Test
    void longInputIsTruncatedBeforeReachingTheAgent() {
        channel.setAllowUnbound(1);
        properties.setMaxMessageChars(10);
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString())).thenReturn(Flux.empty());

        dispatcher.process(channel, adapter, SECRETS, withText("x".repeat(50)));

        verify(agentService).executeAgentStream(eq(100L), eq("xxxxxxxxxx…"), eq("conv-1"), eq("PLAN"));
    }

    @Test
    void longAnswersAreSplitAtThePlatformLimit() {
        channel.setAllowUnbound(1);
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString()))
                .thenReturn(Flux.just(new StreamChunk("FINAL", "a".repeat(1000) + "\n" + "b".repeat(1000) + "\n" + "c".repeat(500), true)));

        dispatcher.process(channel, adapter, SECRETS, message);

        List<String> texts = sentTexts();
        assertThat(texts).hasSize(3);
        assertThat(texts).allMatch(text -> text.length() <= 1000);
        assertThat(String.join("\n", texts).replace("\n", "")).hasSize(2500);
    }

    @Test
    void errorChunksAndEmptyStreamsStillProduceAReply() {
        channel.setAllowUnbound(1);
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString()))
                .thenReturn(Flux.just(new StreamChunk("ERROR", "工具调用失败", true)));
        dispatcher.process(channel, adapter, SECRETS, message);
        assertThat(sentTexts()).containsExactly("工具调用失败");

        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString())).thenReturn(Flux.empty());
        dispatcher.process(channel, adapter, SECRETS, message);
        assertThat(sentTexts().get(1)).isEqualTo("（没有产生回复）");
    }

    @Test
    void onlyFinalAndErrorChunksAreSentAndApprovalIsAnnouncedOnce() {
        channel.setAllowUnbound(1);
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString())).thenReturn(Flux.just(
                new StreamChunk("REASONING_CHUNK", "内部推理", false),
                new StreamChunk("TOOL_RESULT", "内部工具结果", false),
                new StreamChunk("TOOL_APPROVAL_REQUIRED", "审批", false),
                new StreamChunk("TOOL_APPROVAL_REQUIRED", "审批", false),
                new StreamChunk("FINAL", "第一段", false),
                new StreamChunk("FINAL", "第二段", true)));

        dispatcher.process(channel, adapter, SECRETS, message);

        assertThat(sentTexts()).containsExactly(
                "⏳ 这一步需要审批，已提交审批人在 Lumina 管理台处理；批准后会继续回复。", "第一段第二段");
    }

    @Test
    void welcomeMessagePrecedesTheAnswerOnlyForAFreshPrivateRound() {
        channel.setAllowUnbound(1);
        channel.setWelcomeMessage("欢迎咨询");
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString()))
                .thenReturn(Flux.just(new StreamChunk("FINAL", "回答", true)));

        when(conversationService.resolve(any(), any())).thenReturn(new ChannelConversationService.Round("conv-1", true));
        dispatcher.process(channel, adapter, SECRETS, message);
        assertThat(sentTexts()).containsExactly("欢迎咨询", "回答");

        when(conversationService.resolve(any(), any())).thenReturn(new ChannelConversationService.Round("conv-1", false));
        dispatcher.process(channel, adapter, SECRETS, message);
        assertThat(sentTexts().subList(2, 3)).containsExactly("回答");

        // 群聊即使新开一轮也不发欢迎语（回复全群可见，会刷屏）
        when(conversationService.resolve(any(), any())).thenReturn(new ChannelConversationService.Round("conv-g", true));
        dispatcher.process(channel, adapter, SECRETS, new InboundMessage("msg-g", "staff-1", "", "cid-1", true,
                "你好", Instant.now(), "hook"));
        assertThat(sentTexts().subList(3, 4)).containsExactly("回答");
    }

    // ==================== 异常 ====================

    @Test
    void businessRejectionsBecomeFriendlyRepliesAndClearTheContext() {
        channel.setAllowUnbound(1);
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString()))
                .thenThrow(new BusinessException(ErrorCode.AGENT_RATE_LIMITED));

        dispatcher.process(channel, adapter, SECRETS, message);

        assertThat(sentTexts()).containsExactly("Agent 当前繁忙，请稍后再试。");
        assertThat(BaseContext.current()).isNull();
    }

    @Test
    void friendlyRepliesCoverKnownErrorCodes() {
        assertThat(InboundMessageDispatcherImpl.friendly(new BusinessException(ErrorCode.BUDGET_EXCEEDED))).contains("预算");
        assertThat(InboundMessageDispatcherImpl.friendly(new BusinessException(ErrorCode.AGENT_SUSPENDED))).contains("暂不可用");
        assertThat(InboundMessageDispatcherImpl.friendly(new BusinessException(ErrorCode.AGENT_INPUT_DENIED, "包含敏感指令")))
                .isEqualTo("包含敏感指令");
        assertThat(InboundMessageDispatcherImpl.friendly(new BusinessException(ErrorCode.INTERNAL_ERROR))).isEqualTo("处理失败，请稍后再试。");
    }

    @Test
    void unexpectedFailuresBecomeAGenericReplyAndAFailedAudit() {
        channel.setAllowUnbound(1);
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("boom"));

        dispatcher.process(channel, adapter, SECRETS, message);

        assertThat(sentTexts()).containsExactly("处理失败，请稍后再试。");
        ArgumentCaptor<AuditEvent> audit = ArgumentCaptor.forClass(AuditEvent.class);
        verify(publisher).publishEvent(audit.capture());
        assertThat(audit.getValue().isSuccess()).isFalse();
        assertThat(audit.getValue().getModule()).isEqualTo("inbound_channel");
        assertThat(audit.getValue().getTenantId()).isEqualTo(3L);
        assertThat(audit.getValue().getAgentId()).isEqualTo(100L);
        assertThat(audit.getValue().getRequestMethod()).isEqualTo("IM");
    }

    @Test
    void everyProcessedMessageIsAuditedWithoutItsContent() {
        channel.setAllowUnbound(1);
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString()))
                .thenReturn(Flux.just(new StreamChunk("FINAL", "回答", true)));

        dispatcher.process(channel, adapter, SECRETS, withText("我的密码是 123456"));

        ArgumentCaptor<AuditEvent> audit = ArgumentCaptor.forClass(AuditEvent.class);
        verify(publisher).publishEvent(audit.capture());
        assertThat(audit.getValue().isSuccess()).isTrue();
        assertThat(audit.getValue().getDescription()).doesNotContain("123456");
        assertThat(audit.getValue().getUsername()).isEqualTo("channel#5:staff-1");
        assertThat(audit.getValue().getTargetId()).isEqualTo("5");
    }

    // ==================== 入队 ====================

    @Test
    void dispatchDeduplicatesByMessageIdBeforeQueueing() {
        when(redisCacheManager.setIfAbsent(anyString(), any(), any())).thenReturn(false);

        dispatcher.dispatch(channel, adapter, SECRETS, List.of(message, withText("另一条")));

        verify(bindingService, never()).touchLastSeen(any(), anyString());
        verify(adapter, never()).send(any(), any(), anyString());
    }

    @Test
    void dispatchQueuesEachNewMessageOnce() {
        channel.setAllowUnbound(1);
        when(redisCacheManager.setIfAbsent(anyString(), any(), any())).thenReturn(true);
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString()))
                .thenReturn(Flux.just(new StreamChunk("FINAL", "回答", true)));

        dispatcher.dispatch(channel, adapter, SECRETS, List.of(message, new InboundMessage("msg-2", "staff-1", "", "cid-1",
                false, "第二条", Instant.now(), "hook")));

        verify(agentService, times(2)).executeAgentStream(any(), anyString(), anyString(), anyString());
        verify(bindingService, times(2)).touchLastSeen(channel, "staff-1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFullPoolTellsTheUserInsteadOfBlockingTheCallbackThread() {
        ObjectProvider<ApplicationEventPublisher> publishers = mock(ObjectProvider.class);
        InboundMessageDispatcherImpl saturated = new InboundMessageDispatcherImpl(properties, redisCacheManager,
                bindingService, conversationService, agentService, task -> {
                    throw new RejectedExecutionException("pool full");
                }, publishers, mock(ObjectProvider.class));
        when(redisCacheManager.setIfAbsent(anyString(), any(), any())).thenReturn(true);

        saturated.dispatch(channel, adapter, SECRETS, List.of(message));

        assertThat(sentTexts()).containsExactly(InboundMessageDispatcherImpl.BUSY_TEXT);
        verifyNoInteractions(agentService);
    }

    @Test
    void aSendFailureStopsTheRemainingPartsAndNeverPropagates() {
        channel.setAllowUnbound(1);
        when(agentService.executeAgentStream(any(), anyString(), anyString(), anyString()))
                .thenReturn(Flux.just(new StreamChunk("FINAL", "a".repeat(2500), true)));
        doThrow(new io.lumina.agent.channel.ChannelSendException("平台限流"))
                .when(adapter).send(any(), any(), eq("a".repeat(1000)));

        dispatcher.process(channel, adapter, SECRETS, message);

        verify(adapter, times(1)).send(any(), any(), anyString());
        assertThat(BaseContext.current()).isNull();
    }

    // ==================== 工具方法 ====================

    @Test
    void anonymousUsernameIsCappedToTheAuditColumn() {
        InboundMessage longId = new InboundMessage("m", "u".repeat(120), "", "c", false, "x", Instant.now(), "h");
        LoginContext context = InboundMessageDispatcherImpl.anonymousContext(channel, longId);

        assertThat(context.username()).hasSizeLessThanOrEqualTo(50).startsWith("channel#5:").endsWith("…");
        assertThat(InboundMessageDispatcherImpl.anonymousContext(channel, message).username()).isEqualTo("channel#5:staff-1");
    }

    @Test
    void splitPrefersLineBreaksAndNormalizesWindowsNewlines() {
        assertThat(InboundMessageDispatcherImpl.split("a\r\nb", 1000)).containsExactly("a\nb");
        assertThat(InboundMessageDispatcherImpl.split("", 1000)).containsExactly("");
        assertThat(InboundMessageDispatcherImpl.split(null, 1000)).containsExactly("");
        String text = "x".repeat(600) + "\n" + "y".repeat(600) + "\n" + "z".repeat(10);
        List<String> parts = InboundMessageDispatcherImpl.split(text, 1000);
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0)).isEqualTo("x".repeat(600));
        assertThat(String.join("", parts)).isEqualTo(text);
    }

    private List<String> sentTexts() {
        ArgumentCaptor<String> texts = ArgumentCaptor.forClass(String.class);
        verify(adapter, org.mockito.Mockito.atLeastOnce()).send(any(), any(), texts.capture());
        return texts.getAllValues();
    }

    private static InboundMessage withText(String text) {
        return new InboundMessage("msg-" + text, "staff-1", "张三", "cid-1", false, text, Instant.now(), "hook");
    }
}
