package io.lumina.agent.engine.impl;

import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import io.lumina.agent.config.LuminaAgentProperties;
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
import org.mockito.invocation.Invocation;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Agent 状态存储的接入范围
 *
 * <p>带会话的执行按会话共享 Agent 状态（跨实例）；不带会话的执行不能落 Agent 状态——SDK 在没有 sessionId 时
 * 会退回用 Agent 名当会话键，同一个 Agent 的所有无会话执行就共用一份不断增长的历史（跨用户、跨租户）。
 * 用真实的 ReActAgent 走一遍引擎的同步路径，以状态存储被怎么调用为准。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class DefaultAgentExecutionEngineStateStoreTest {

    /** 只会回一段文本的模型 */
    static final class TextModel extends ChatModelBase {
        final List<List<String>> inputsSeen = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> msgs, List<ToolSchema> tools, GenerateOptions options) {
            inputsSeen.add(msgs.stream().map(m -> m.getRole().name()).toList());
            return Flux.just(
                    new ChatResponse("t1", List.<ContentBlock>of(TextBlock.builder().text("OK").build()), null, Map.of(), null),
                    new ChatResponse("t1", List.of(), new ChatUsage(3, 1, 4), Map.of(), "stop"));
        }

        @Override
        public String getModelName() {
            return "scripted-text";
        }
    }

    private TextModel model;
    private RedisAgentStateStore stateStore;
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
        engine = new DefaultAgentExecutionEngine(
                mock(ConfigLoader.class), promptLoader, mock(MemoryManager.class), props, chatModelFactory,
                llmResilience, mock(ApplicationContext.class), null, null, null,
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), null, null);
        ReflectionTestUtils.setField(engine, "redisAgentStateStore", stateStore);
        model = new TextModel();
        when(chatModelFactory.create(any(), any(), any())).thenReturn(model);
        when(llmResilience.execute(anyString(), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        BaseContext.setTenantId(7L);
        BaseContext.setUserId(42L);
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

    @Test
    void conversationlessExecutionDoesNotTouchTheSharedAgentState() {
        String result = engine.executeSync("biz", "任务", config(), null).getResult();

        assertThat(result).isEqualTo("OK");
        // 不读、不写：没有会话就没有可共享的东西，更不能落到 Agent 名下的那份
        verifyNoInteractions(stateStore);
        // 模型只看到系统提示与本次任务，没有别的执行留下的历史
        assertThat(model.inputsSeen).hasSize(1);
        assertThat(model.inputsSeen.get(0)).containsExactly("SYSTEM", "USER");
    }

    @Test
    void conversationExecutionSharesStateUnderTheConversationId() {
        BaseContext.setConversationId("c1");

        engine.executeSync("biz", "任务", config(), "c1");

        // 保存时的会话键 = 会话 ID，且没有任何一次保存落到别的键上（save 有单条与列表两个重载，按调用记录判断）
        List<Invocation> saves = mockingDetails(stateStore).getInvocations().stream()
                .filter(inv -> inv.getMethod().getName().equals("save"))
                .toList();
        assertThat(saves).isNotEmpty();
        assertThat(saves).allSatisfy(inv -> {
            String sessionKey = inv.getArgument(1);
            assertThat(sessionKey).isEqualTo("c1");
        });
    }
}
