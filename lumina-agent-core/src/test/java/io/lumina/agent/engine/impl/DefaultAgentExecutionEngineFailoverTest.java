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
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.model.ChatModelFactory;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.agent.resilience.LlmResilienceWrapper;
import io.lumina.agent.tracing.TraceCollector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 主备切换在引擎的两条执行路径上都要生效（真实 ReActAgent 循环）
 *
 * <p>同步与流式走同一条 Provider 链、同一个切换条件；链上每个 Provider 都用完整的 Agent 构建
 * （生成参数继承主配置，只换模型 / 协议 / Key / 地址）；流式只在还没发过分片时切换。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class DefaultAgentExecutionEngineFailoverTest {

    private final ChatModelFactory chatModelFactory = mock(ChatModelFactory.class);

    /** 模型工厂收到过的模型配置（按调用顺序） */
    private final List<AgentConfig.LLMConfig> created = new CopyOnWriteArrayList<>();

    /** 各用例登记的模型脚本（模型名 → 它的流）；没登记的模型名一律连不上 */
    private final List<Function<String, Flux<ChatResponse>>> scripts = new CopyOnWriteArrayList<>();

    private DefaultAgentExecutionEngine engine;

    @BeforeEach
    void setUp() {
        LuminaAgentProperties props = new LuminaAgentProperties();
        props.getLlm().setApiKey("global-key");
        PromptLoader promptLoader = mock(PromptLoader.class);
        when(promptLoader.resolveSystemPrompt(any(), any())).thenAnswer(inv -> inv.getArgument(0));
        LlmResilienceWrapper llmResilience = mock(LlmResilienceWrapper.class);
        when(llmResilience.execute(anyString(), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        engine = new DefaultAgentExecutionEngine(
                mock(ConfigLoader.class), promptLoader, new MemoryManager(), props, chatModelFactory,
                llmResilience, mock(ApplicationContext.class), null, null, null,
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), null, null);
        TraceCollector traceCollector = new TraceCollector(new com.fasterxml.jackson.databind.ObjectMapper());
        ReflectionTestUtils.setField(traceCollector, "traceSink", (io.lumina.agent.tracing.TraceSink) ctx -> { });
        ReflectionTestUtils.setField(engine, "traceCollector", traceCollector);
        when(chatModelFactory.create(any(), any(), any())).thenAnswer(inv -> {
            AgentConfig.LLMConfig llmConfig = inv.getArgument(0);
            created.add(llmConfig);
            return scripted(llmConfig.getModelName());
        });
        io.lumina.common.core.BaseContext.setTenantId(7L);
        io.lumina.common.core.BaseContext.setUserId(42L);
    }

    @AfterEach
    void tearDown() {
        io.lumina.common.core.BaseContext.clear();
    }

    private void script(String modelName, Supplier<Flux<ChatResponse>> behaviour) {
        scripts.add(name -> name.equals(modelName) ? behaviour.get() : null);
    }

    private ChatModelBase scripted(String modelName) {
        return new ChatModelBase() {
            @Override
            protected Flux<ChatResponse> doStream(List<Msg> msgs, List<ToolSchema> tools, GenerateOptions options) {
                for (Function<String, Flux<ChatResponse>> s : scripts) {
                    Flux<ChatResponse> hit = s.apply(modelName);
                    if (hit != null) {
                        return hit;
                    }
                }
                return Flux.error(new IOException("Connection refused"));
            }

            @Override
            public String getModelName() {
                return modelName;
            }
        };
    }

    private static Flux<ChatResponse> answer(String text) {
        return Flux.just(
                new ChatResponse("t1", List.<ContentBlock>of(TextBlock.builder().text(text).build()), null, Map.of(), null),
                new ChatResponse("t1", List.of(), new ChatUsage(3, 1, 4), Map.of(), "stop"));
    }

    private static AgentConfig config() {
        AgentConfig config = new AgentConfig();
        config.setAgentId(1L);
        config.setAgentName("tester");
        config.setAgentType("ReAct");
        config.setPromptTemplate("You are a helper.");
        AgentConfig.LLMConfig primary = new AgentConfig.LLMConfig();
        primary.setModelType("openai");
        primary.setModelName("primary-model");
        primary.setApiKey("primary-key");
        primary.setTemperature(0.25);
        primary.setMaxTokens(1234);
        primary.setTopP(0.5);
        AgentConfig.FallbackProvider fallback = new AgentConfig.FallbackProvider();
        fallback.setModelType("anthropic");
        fallback.setModelName("fallback-model");
        config.setLlmConfig(primary);
        config.getLlmConfig().setFallbackProviders(List.of(fallback));
        return config;
    }

    /** 流里出现的所有非空文字（正文分片 + FINAL 全文），拼接在一起 */
    private static String textOf(List<StreamChunk> chunks) {
        return chunks.stream().filter(c -> c.content() != null).map(StreamChunk::content).reduce("", String::concat);
    }

    @Test
    void streamFallsOverToTheNextProviderWhenTheFirstFailsBeforeEmittingAnything() {
        script("fallback-model", () -> answer("FROM-FALLBACK"));

        List<StreamChunk> chunks = engine.executeStream("biz", "你好", config(), "c-failover-1").collectList().block();

        assertThat(textOf(chunks)).isEqualTo("FROM-FALLBACKFROM-FALLBACK"); // 正文分片 + FINAL 全文，主 Provider 一个字都没出
        assertThat(chunks).noneMatch(c -> StreamEventType.ERROR.equals(c.type()));
        assertThat(created).extracting(AgentConfig.LLMConfig::getModelName)
                .containsExactly("primary-model", "fallback-model");
        // 备选 Provider 继承主配置的生成参数，模型 / 协议用它自己的
        AgentConfig.LLMConfig fallback = created.get(1);
        assertThat(fallback.getModelType()).isEqualTo("anthropic");
        assertThat(fallback.getTemperature()).isEqualTo(0.25);
        assertThat(fallback.getMaxTokens()).isEqualTo(1234);
        assertThat(fallback.getTopP()).isEqualTo(0.5);
    }

    @Test
    void aStreamThatAlreadyStartedAnsweringIsNotSwitched() {
        script("primary-model", () -> Flux.concat(answer("PARTIAL"), Flux.error(new IOException("Connection refused"))));
        script("fallback-model", () -> answer("FROM-FALLBACK"));

        // 流式入口把失败收成一个 ERROR 事件（不让流自身报错）：这里要是这个错误，而不是换了 Provider 重新作答
        List<StreamChunk> chunks = engine.executeStream("biz", "你好", config(), "c-failover-2").collectList().block();

        assertThat(chunks).anyMatch(c -> StreamEventType.ERROR.equals(c.type())
                && c.content() != null && c.content().contains("Connection refused"));
        assertThat(textOf(chunks)).doesNotContain("FROM-FALLBACK");
        assertThat(created).extracting(AgentConfig.LLMConfig::getModelName).containsExactly("primary-model");
    }

    @Test
    void syncFallsOverTooAndEveryProviderRunsTheFullAgent() {
        script("fallback-model", () -> answer("FROM-FALLBACK"));

        ExecuteResult result = engine.executeSync("biz", "你好", config(), null);

        assertThat(result.getSuccess()).isTrue();
        assertThat(result.getResult()).isEqualTo("FROM-FALLBACK");
        assertThat(created).extracting(AgentConfig.LLMConfig::getModelName)
                .containsExactly("primary-model", "fallback-model");
        assertThat(created.get(1).getTemperature()).isEqualTo(0.25);
        assertThat(created.get(1).getMaxTokens()).isEqualTo(1234);
    }

    @Test
    void whenEveryProviderFailsTheExecutionFails() {
        ExecuteResult result = engine.executeSync("biz", "你好", config(), null);

        assertThat(result.getSuccess()).isFalse();
        assertThat(created).extracting(AgentConfig.LLMConfig::getModelName)
                .containsExactly("primary-model", "fallback-model");
    }
}
