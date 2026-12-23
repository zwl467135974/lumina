package io.lumina.agent.engine.impl;

import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.journal.ResumeContext;
import io.lumina.agent.loader.ConfigLoader;
import io.lumina.agent.loader.PromptLoader;
import io.lumina.agent.manager.MemoryManager;
import io.lumina.agent.memory.RedisAgentStateStore;
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.model.ChatModelFactory;
import io.lumina.agent.resilience.LlmResilienceWrapper;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 引擎的续跑入口（C5）
 *
 * <p>续跑不重新构建上下文：模型收到的就是 {@link ResumeContext#contextMessages()}（系统提示由 SDK 带上）；
 * 不加载历史记忆、不保存用户消息（只补这次的助手回复）；即使带会话也不注入 AgentStateStore
 * （上下文完全由事件日志还原，不能再拼进会话持久化的状态）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class DefaultAgentExecutionEngineResumeTest {

    /** 只会回一段文本的模型 */
    static final class TextModel extends ChatModelBase {
        final List<List<String>> inputsSeen = new CopyOnWriteArrayList<>();

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> msgs, List<ToolSchema> tools, GenerateOptions options) {
            inputsSeen.add(msgs.stream().map(m -> m.getRole().name()).toList());
            return Flux.just(
                    new ChatResponse("t1", List.<ContentBlock>of(TextBlock.builder().text("续跑完成").build()), null, Map.of(), null),
                    new ChatResponse("t1", List.of(), new ChatUsage(3, 1, 4), Map.of(), "stop"));
        }

        @Override
        public String getModelName() {
            return "scripted-text";
        }
    }

    private TextModel model;
    private RedisAgentStateStore stateStore;
    private MemoryManager memoryManager;
    private DefaultAgentExecutionEngine engine;

    @BeforeEach
    void setUp() {
        LuminaAgentProperties props = new LuminaAgentProperties();
        props.getLlm().setApiKey("test-key");
        PromptLoader promptLoader = mock(PromptLoader.class);
        when(promptLoader.fillTemplate(anyString(), anyString())).thenAnswer(inv -> inv.getArgument(1));
        ChatModelFactory chatModelFactory = mock(ChatModelFactory.class);
        LlmResilienceWrapper llmResilience = mock(LlmResilienceWrapper.class);
        stateStore = mock(RedisAgentStateStore.class);
        memoryManager = mock(MemoryManager.class);
        engine = new DefaultAgentExecutionEngine(
                mock(ConfigLoader.class), promptLoader, memoryManager, props, chatModelFactory,
                llmResilience, mock(ApplicationContext.class), null, null, null,
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), null, null);
        ReflectionTestUtils.setField(engine, "redisAgentStateStore", stateStore);
        // 引擎的 Trace 收集器（没有事件出口 → 不写日志）：续跑标记挂在这次 Trace 上，Agent 构建时据此不注入状态存储
        ReflectionTestUtils.setField(engine, "traceCollector",
                new io.lumina.agent.tracing.TraceCollector(new com.fasterxml.jackson.databind.ObjectMapper()));
        model = new TextModel();
        when(chatModelFactory.create(any(), any(), any())).thenReturn(model);
        when(llmResilience.execute(anyString(), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        BaseContext.setTenantId(7L);
        BaseContext.setUserId(42L);
        BaseContext.setConversationId("c1");
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static AgentConfig config() {
        AgentConfig config = new AgentConfig();
        config.setAgentId(1L);
        config.setAgentName("tester");
        config.setAgentType("ReAct");
        config.setPromptTemplate("You are a helper.");
        return config;
    }

    private static ResumeContext resume() {
        return new ResumeContext("run-1", 9L, List.of(
                Msg.builder().role(MsgRole.USER).textContent("原任务").build(),
                Msg.builder().role(MsgRole.ASSISTANT).textContent("做到一半").build(),
                Msg.builder().role(MsgRole.USER).name(ResumeContext.NOTE_NAME).textContent(ResumeContext.NOTE_TEXT).build()),
                List.of());
    }

    @Test
    void resumeSyncSendsTheResumeContextAndSkipsHistoryStateAndUserMemory() {
        String result = engine.resumeSync("biz", "原任务", config(), "c1", resume()).getResult();

        assertThat(result).isEqualTo("续跑完成");
        // 模型收到的是：SDK 的系统提示 + 续跑上下文原样（没有历史记忆、没有重建的用户提示）
        assertThat(model.inputsSeen).hasSize(1);
        assertThat(model.inputsSeen.get(0)).containsExactly("SYSTEM", "USER", "ASSISTANT", "USER");
        // 带会话也不注入 AgentStateStore（不读、不写）
        verifyNoInteractions(stateStore);
        // 不保存用户消息（原执行已经记过），只补这次的助手回复
        verify(memoryManager, never()).addMemory(eq("c1"), eq("user"), anyString());
        verify(memoryManager).addMemory(eq("c1"), eq("assistant"), eq("续跑完成"));
    }

    @Test
    void resumeSyncRequiresAResumeContext() {
        assertThatThrownBy(() -> engine.resumeSync("biz", "原任务", config(), null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
