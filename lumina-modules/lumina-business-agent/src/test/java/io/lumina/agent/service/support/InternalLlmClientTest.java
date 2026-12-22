package io.lumina.agent.service.support;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.Model;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.model.ChatModelFactory;
import io.lumina.agent.resilience.LlmResilienceWrapper;
import io.lumina.agent.service.BudgetService;
import io.lumina.agent.tracing.TraceCollector;
import io.lumina.agent.tracing.TraceContext;
import io.lumina.agent.tracing.TraceStep;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginContext;
import io.lumina.common.exception.BusinessException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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

import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * InternalLlmClient 单元测试
 *
 * <p>固定住内部 LLM 调用薄通道的四道治理：预算检查、熔断/重试包装、Trace 落库（含 token 计量与归属）、指标；
 * 以及"失败要上抛、由调用方决定降级"的约定。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InternalLlmClientTest {

    @Mock
    private ChatModelFactory chatModelFactory;

    @Mock
    private LlmResilienceWrapper resilience;

    @Mock
    private TraceCollector traceCollector;

    @Mock
    private BudgetService budgetService;

    @Mock
    private Model model;

    @Mock
    private ObjectProvider<MeterRegistry> meterProvider;

    private LuminaAgentProperties properties;

    private SimpleMeterRegistry registry;

    private InternalLlmClient client;

    @BeforeEach
    void setUp() {
        properties = new LuminaAgentProperties();
        properties.getLlm().setApiKey("test-key");
        registry = new SimpleMeterRegistry();
        when(meterProvider.getIfAvailable()).thenReturn(registry);
        when(chatModelFactory.create(any(), any(), anyString())).thenReturn(model);
        when(resilience.execute(anyString(), any())).thenAnswer(invocation -> {
            Supplier<?> supplier = invocation.getArgument(1);
            return supplier.get();
        });
        client = org.mockito.Mockito.spy(new InternalLlmClient(chatModelFactory, properties, resilience,
                traceCollector, budgetService, meterProvider));
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static Msg answer(String text, int in, int out) {
        return Msg.builder().role(MsgRole.ASSISTANT).textContent(text)
                .usage(new ChatUsage(in, out, 0.1)).build();
    }

    private static Msg user(String text) {
        return Msg.builder().role(MsgRole.USER).textContent(text).build();
    }

    @Test
    void completeGoesThroughBudgetResilienceAndTraceWithTokenAccounting() {
        BaseContext.setCurrent(new LoginContext(3L, 7L, "alice", new String[]{"TENANT_USER"}, new String[0]));
        doReturn(answer("摘要结果", 12, 8)).when(client).invoke(eq("context-summarizer"), eq(model), eq("sys"), anyList());
        AgentConfig.LLMConfig override = new AgentConfig.LLMConfig();
        override.setMaxTokens(300);

        InternalLlmClient.Result result = client.complete(InternalLlmClient.Request.builder()
                .purpose("context-summarizer")
                .agentId(5L)
                .conversationUuid("conv-1")
                .systemPrompt("sys")
                .messages(List.of(user("hello world")))
                .llmConfig(override)
                .build());

        // 1) 预算检查（归属 Agent + 会话）
        verify(budgetService).checkBudget(5L, "conv-1");
        // 2) 模型用调用方覆盖配置 + 解析出的 API Key 创建
        verify(chatModelFactory).create(eq(override), eq(properties.getLlm()), eq("test-key"));
        // 3) 走熔断/重试包装
        verify(resilience).execute(eq("internal-llm:context-summarizer"), any());
        // 4) 返回值与 token 计量
        assertThat(result.text()).isEqualTo("摘要结果");
        assertThat(result.promptTokens()).isEqualTo(12);
        assertThat(result.completionTokens()).isEqualTo(8);
        assertThat(result.totalTokens()).isEqualTo(20);

        // 5) Trace：独立落库（不碰 ThreadLocal），归属 / token / 步骤齐全
        ArgumentCaptor<TraceContext> trace = ArgumentCaptor.forClass(TraceContext.class);
        verify(traceCollector).saveStandalone(trace.capture());
        TraceContext ctx = trace.getValue();
        assertThat(ctx.getAgentType()).isEqualTo(InternalLlmClient.AGENT_TYPE);
        assertThat(ctx.getAgentName()).isEqualTo("internal_llm:context-summarizer");
        assertThat(ctx.getAgentId()).isEqualTo(5L);
        assertThat(ctx.getConversationUuid()).isEqualTo("conv-1");
        assertThat(ctx.getTenantId()).isEqualTo(3L);
        assertThat(ctx.getCreateBy()).isEqualTo(7L);
        assertThat(ctx.getStatus()).isEqualTo("SUCCESS");
        assertThat(ctx.getTotalPromptTokens()).isEqualTo(12);
        assertThat(ctx.getTotalCompletionTokens()).isEqualTo(8);
        assertThat(ctx.getOutputText()).isEqualTo("摘要结果");
        assertThat(ctx.getInputText()).contains("[context-summarizer]").contains("hello world");
        assertThat(ctx.getSteps()).hasSize(1);
        TraceStep step = ctx.getSteps().get(0);
        assertThat(step.getType()).isEqualTo("REASONING");
        assertThat(step.getPromptTokens()).isEqualTo(12);
        assertThat(step.getCompletionTokens()).isEqualTo(8);

        // 6) 指标
        assertThat(registry.get("agent.internal.llm.calls").tags("purpose", "context-summarizer", "result", "success")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get("agent.internal.llm.tokens").tags("purpose", "context-summarizer", "kind", "input")
                .counter().count()).isEqualTo(12.0);
        assertThat(registry.get("agent.internal.llm.tokens").tags("purpose", "context-summarizer", "kind", "output")
                .counter().count()).isEqualTo(8.0);
    }

    @Test
    void attributionFallsBackToBaseContextAndBudgetCanBeTurnedOff() {
        BaseContext.setCurrent(new LoginContext(3L, 7L, "alice", new String[0], new String[0]));
        BaseContext.setAgentId(42L);
        BaseContext.setConversationId("conv-from-ctx");
        doReturn(answer("ok", 1, 1)).when(client).invoke(anyString(), any(), anyString(), anyList());

        client.complete(InternalLlmClient.Request.builder()
                .purpose("reflective-memory").systemPrompt("s").messages(List.of(user("x"))).build());

        verify(budgetService).checkBudget(42L, "conv-from-ctx");
        ArgumentCaptor<TraceContext> trace = ArgumentCaptor.forClass(TraceContext.class);
        verify(traceCollector).saveStandalone(trace.capture());
        assertThat(trace.getValue().getAgentId()).isEqualTo(42L);
        assertThat(trace.getValue().getConversationUuid()).isEqualTo("conv-from-ctx");

        // 显式关闭预算检查
        org.mockito.Mockito.clearInvocations(budgetService);
        client.complete(InternalLlmClient.Request.builder()
                .purpose("llm-judge").agentId(9L).systemPrompt("s").messages(List.of(user("x")))
                .checkBudget(false).build());
        verify(budgetService, never()).checkBudget(any(), any());
    }

    @Test
    void noAgentMeansNoBudgetCheck() {
        doReturn(answer("ok", 1, 1)).when(client).invoke(anyString(), any(), anyString(), anyList());

        client.complete(InternalLlmClient.Request.builder()
                .purpose("llm-judge").systemPrompt("s").messages(List.of(user("x"))).build());

        verify(budgetService, never()).checkBudget(any(), any());
        verify(traceCollector).saveStandalone(any());
    }

    @Test
    void budgetExceededIsRejectedBeforeAnyModelCall() {
        BaseContext.setCurrent(new LoginContext(3L, 7L, "alice", new String[0], new String[0]));
        doThrow(new BusinessException(ErrorCode.BUDGET_EXCEEDED, "预算已耗尽"))
                .when(budgetService).checkBudget(5L, null);

        assertThatThrownBy(() -> client.complete(InternalLlmClient.Request.builder()
                .purpose("memory-compaction").agentId(5L).systemPrompt("s").messages(List.of(user("x"))).build()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.BUDGET_EXCEEDED);

        verify(chatModelFactory, never()).create(any(), any(), any());
        verify(resilience, never()).execute(anyString(), any());
        ArgumentCaptor<TraceContext> trace = ArgumentCaptor.forClass(TraceContext.class);
        verify(traceCollector).saveStandalone(trace.capture());
        assertThat(trace.getValue().getStatus()).isEqualTo("FAILED");
        assertThat(registry.get("agent.internal.llm.calls").tags("purpose", "memory-compaction", "result", "failed")
                .counter().count()).isEqualTo(1.0);
    }

    @Test
    void failuresAreTracedAndRethrownForTheCallerToDegrade() {
        doThrow(new IllegalStateException("circuit open")).when(resilience).execute(anyString(), any());

        assertThatThrownBy(() -> client.complete(InternalLlmClient.Request.builder()
                .purpose("complexity-router").systemPrompt("s").messages(List.of(user("x"))).build()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("circuit open");

        ArgumentCaptor<TraceContext> trace = ArgumentCaptor.forClass(TraceContext.class);
        verify(traceCollector).saveStandalone(trace.capture());
        assertThat(trace.getValue().getStatus()).isEqualTo("FAILED");
        assertThat(trace.getValue().getOutputText()).contains("circuit open");
    }

    @Test
    void aMissingPurposeIsRejected() {
        assertThatThrownBy(() -> client.complete(InternalLlmClient.Request.builder().purpose(" ").build()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void missingApiKeyFailsFastUnlessEnvironmentProvidesOne() {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getenv("LLM_API_KEY") == null
                && System.getenv("DASHSCOPE_API_KEY") == null, "环境变量里已有 Key，跳过缺失用例");
        properties.getLlm().setApiKey("");

        assertThatThrownBy(() -> client.resolveApiKey())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("LLM API Key");
    }

    @Test
    void apiKeyPrefersConfiguredValue() {
        assertThat(client.resolveApiKey()).isEqualTo("test-key");
    }

    @Test
    void traceAssemblyFailureNeverBreaksTheCall() {
        doReturn(answer("ok", 1, 1)).when(client).invoke(anyString(), any(), anyString(), anyList());
        doThrow(new RuntimeException("trace boom")).when(traceCollector).saveStandalone(any());

        InternalLlmClient.Result result = client.complete(InternalLlmClient.Request.builder()
                .purpose("reflective-memory").systemPrompt("s").messages(List.of(user("x"))).build());

        assertThat(result.text()).isEqualTo("ok");
    }
}
