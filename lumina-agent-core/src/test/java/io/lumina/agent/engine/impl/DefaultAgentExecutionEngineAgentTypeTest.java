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
import io.lumina.agent.engine.AgentRuntime;
import io.lumina.agent.engine.AgentTypeHandler;
import io.lumina.agent.loader.ConfigLoader;
import io.lumina.agent.loader.PromptLoader;
import io.lumina.agent.manager.EnhancedToolManager;
import io.lumina.agent.manager.MemoryManager;
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.model.ChatModelFactory;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.agent.plugin.Disposable;
import io.lumina.agent.resilience.LlmResilienceWrapper;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Agent 类型分发注册表的端到端语义
 *
 * <p>同步与流式两条路径从同一张注册表取执行器：登记即生效、撤销后回到默认、没有登记的类型走 ReAct。
 * 断言落在真实执行结果上（脚本化模型真的跑起来），不只看分发方法的返回值。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class DefaultAgentExecutionEngineAgentTypeTest {

    private static final String REACT_REPLY = "来自 ReAct 的回复";

    /** 脚本化模型：回一段文本就结束 */
    static class ScriptedModel extends ChatModelBase {

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> msgs, List<ToolSchema> tools, GenerateOptions options) {
            return Flux.just(new ChatResponse("t1",
                    List.<ContentBlock>of(TextBlock.builder().text(REACT_REPLY).build()), null, Map.of(), null),
                    new ChatResponse("t1", List.of(), new ChatUsage(3, 1, 4), Map.of(), "stop"));
        }

        @Override
        public String getModelName() {
            return "scripted-text";
        }
    }

    private ChatModelFactory chatModelFactory;

    private EnhancedToolManager toolManager;

    private DefaultAgentExecutionEngine engine;

    @BeforeEach
    void setUp() {
        LuminaAgentProperties props = new LuminaAgentProperties();
        props.getLlm().setApiKey("test-key");
        PromptLoader promptLoader = mock(PromptLoader.class);
        when(promptLoader.resolveSystemPrompt(any(), any())).thenAnswer(inv -> inv.getArgument(0));
        chatModelFactory = mock(ChatModelFactory.class);
        LlmResilienceWrapper llmResilience = mock(LlmResilienceWrapper.class);
        toolManager = new EnhancedToolManager(mock(ApplicationContext.class));
        engine = new DefaultAgentExecutionEngine(
                mock(ConfigLoader.class), promptLoader, new MemoryManager(), props, chatModelFactory,
                llmResilience, mock(ApplicationContext.class), toolManager,
                null, null, new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), null, null);
        when(llmResilience.execute(anyString(), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        when(chatModelFactory.create(any(), any(), any())).thenReturn(new ScriptedModel());
        BaseContext.setTenantId(7L);
        BaseContext.setUserId(42L);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static Msg text(String content) {
        return Msg.builder().role(MsgRole.ASSISTANT).textContent(content).build();
    }

    private static AgentConfig config(String agentType) {
        AgentConfig config = new AgentConfig();
        config.setAgentId(null);
        config.setAgentName("tester");
        config.setAgentType(agentType);
        config.setPromptTemplate("You are a helper.");
        return config;
    }

    /** 只实现 execute 的类型：固定回复，并记下被调用时的 Agent 类型 */
    private AgentTypeHandler fixed(String type, String reply, List<String> calls) {
        return new AgentTypeHandler() {
            @Override
            public String type() {
                return type;
            }

            @Override
            public Msg execute(AgentConfig config, List<Msg> messages, AgentRuntime runtime) {
                calls.add("execute:" + config.getAgentType());
                return text(reply);
            }
        };
    }

    private List<StreamChunk> stream(String agentType) {
        return engine.executeStream("biz", "你好", config(agentType), null).collectList().block();
    }

    @Test
    void builtinTypesAreRegisteredAndUnknownTypesResolveToTheDefault() {
        assertThat(engine.agentTypes().types()).containsExactly("multiagent", "planandexecute", "react");
        // 类型名不区分大小写
        assertThat(engine.agentTypes().resolve("PlanAndExecute")).isSameAs(engine.agentTypes().resolve("planandexecute"));
        assertThat(engine.agentTypes().resolve("MultiAgent")).isNotSameAs(engine.agentTypes().resolve("react"));

        // 没有登记的类型（Explore / RAG / 任意写错的）与空值一律走默认的 ReAct
        AgentTypeHandler react = engine.agentTypes().resolve("react");
        for (String unknown : new String[]{"Explore", "RAG", "no-such-type", "", null}) {
            assertThat(engine.agentTypes().resolve(unknown)).isSameAs(react);
        }
        assertThat(engine.agentTypes().isRegistered("Explore")).isFalse();
    }

    @Test
    void unknownTypeRunsAsReactOnBothPaths() {
        ExecuteResult sync = engine.executeSync("biz", "你好", config("no-such-type"), null);
        assertThat(sync.getResult()).contains(REACT_REPLY);

        List<StreamChunk> chunks = stream("no-such-type");
        assertThat(chunks).anyMatch(chunk -> StreamEventType.FINAL.equals(chunk.type())
                && chunk.content().contains(REACT_REPLY) && chunk.last());
    }

    @Test
    void registeredTypeTakesEffectOnSyncAndStreamUntilDisposed() {
        List<String> calls = new CopyOnWriteArrayList<>();
        Disposable handle = engine.agentTypes().register("echo", fixed("echo", "自定义类型的回复", calls), "test");

        // 同步路径
        assertThat(engine.executeSync("biz", "你好", config("ECHO"), null).getResult())
                .isEqualTo("自定义类型的回复");

        // 流式路径：类型名大小写不敏感；只实现 execute 的类型自动获得整段到达的 FINAL
        List<StreamChunk> chunks = stream("Echo");
        assertThat(chunks).extracting(StreamChunk::type).containsExactly(StreamEventType.FINAL);
        assertThat(chunks.get(0).content()).isEqualTo("自定义类型的回复");
        assertThat(chunks.get(0).last()).isTrue();
        assertThat(chunks.get(0).tokenUsage()).isNull();
        // 模型一次都没有被创建——自定义类型没走 ReAct
        verify(chatModelFactory, never()).create(any(), any(), any());
        assertThat(calls).containsExactly("execute:ECHO", "execute:Echo");

        // 撤销登记：类型回到默认
        handle.dispose();
        assertThat(engine.agentTypes().isRegistered("echo")).isFalse();
        assertThat(engine.executeSync("biz", "你好", config("echo"), null).getResult()).contains(REACT_REPLY);
    }

    @Test
    void laterRegistrationOverridesTheBuiltinTypeAndTheOriginalResurfaces() {
        AgentTypeHandler builtin = engine.agentTypes().resolve("MultiAgent");
        Disposable override = engine.agentTypes().register("MultiAgent",
                fixed("MultiAgent", "替换后的实现", new CopyOnWriteArrayList<>()), "test");

        assertThat(engine.executeSync("biz", "你好", config("MultiAgent"), null).getResult())
                .isEqualTo("替换后的实现");
        assertThat(stream("MultiAgent").get(0).content()).isEqualTo("替换后的实现");

        override.dispose();

        assertThat(engine.agentTypes().resolve("MultiAgent")).isSameAs(builtin);
    }

    @Test
    void multiAgentIsDispatchedOnTheStreamPathInsteadOfSilentlyRunningReact() {
        // 用记录器替身内置的 multiagent 执行器：流式入口进来必须命中它（此前流式路径没有这一支，静默按 ReAct 跑）
        List<String> calls = new CopyOnWriteArrayList<>();
        engine.agentTypes().register("MultiAgent", fixed("MultiAgent", "专家汇总", calls), "test");

        List<StreamChunk> chunks = stream("MultiAgent");

        assertThat(calls).containsExactly("execute:MultiAgent");
        assertThat(chunks).extracting(StreamChunk::type).containsExactly(StreamEventType.FINAL);
        assertThat(chunks.get(0).content()).isEqualTo("专家汇总");
        verify(chatModelFactory, never()).create(any(), any(), any());
    }

    @Test
    void runtimeHandsOutTheGovernedModelToolkitAndInvoke() {
        toolManager.registerTool("util.probe", "探针", "util", p -> "ok");
        List<String> observed = new CopyOnWriteArrayList<>();
        engine.agentTypes().register("runtime-probe", new AgentTypeHandler() {
            @Override
            public String type() {
                return "runtime-probe";
            }

            @Override
            public Msg execute(AgentConfig config, List<Msg> messages, AgentRuntime runtime) {
                observed.add("model=" + (runtime.model(config) != null));
                observed.add("toolkit=" + runtime.toolkit(config).getToolNames());
                observed.add("invoke=" + runtime.invoke(Mono.just(text("ok"))).getTextContent());
                return text("done");
            }
        }, "test");

        engine.executeSync("biz", "你好", config("runtime-probe"), null);

        assertThat(observed).containsExactly("model=true", "toolkit=[util.probe]", "invoke=ok");
        // 模型带缓存：同一个配置只经工厂创建一次
        verify(chatModelFactory, times(1)).create(any(), any(), any());
    }

    @Test
    void defaultStreamCarriesTheUsageOfTheSynchronousReply() {
        AgentTypeHandler handler = new AgentTypeHandler() {
            @Override
            public String type() {
                return "with-usage";
            }

            @Override
            public Msg execute(AgentConfig config, List<Msg> messages, AgentRuntime runtime) {
                return Msg.builder().role(MsgRole.ASSISTANT).textContent("带用量")
                        .usage(new ChatUsage(11, 22, 33)).build();
            }
        };
        List<StreamChunk> chunks = handler.stream(config("with-usage"), List.of(), "你好", null)
                .collectList().block();

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).type()).isEqualTo(StreamEventType.FINAL);
        assertThat(chunks.get(0).content()).isEqualTo("带用量");
        assertThat(chunks.get(0).tokenUsage().getPromptTokens()).isEqualTo(11);
        assertThat(chunks.get(0).tokenUsage().getTotalTokens()).isEqualTo(33);
    }

    @Test
    void emptyReplyOnTheStreamPathBecomesAnErrorChunk() {
        engine.agentTypes().register("empty", new AgentTypeHandler() {
            @Override
            public String type() {
                return "empty";
            }

            @Override
            public Msg execute(AgentConfig config, List<Msg> messages, AgentRuntime runtime) {
                return null;
            }
        }, "test");

        List<StreamChunk> chunks = stream("empty");

        assertThat(chunks).extracting(StreamChunk::type).containsExactly(StreamEventType.ERROR);
        assertThat(chunks.get(0).content()).contains("LLM 返回空响应");
    }
}
