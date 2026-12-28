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
import io.lumina.agent.resilience.LlmResilienceWrapper;
import io.lumina.agent.tracing.TraceCollector;
import io.lumina.agent.tracing.TraceContext;
import io.lumina.agent.tracing.TraceSink;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 引擎里的推理链落库时机：开始执行就落"执行中"，收尾必有终态
 *
 * <p>用真实的 ReActAgent 走引擎的执行路径，以落库出口看到的状态为准：
 * <ul>
 *   <li>同步执行：模型还在生成时，"执行中"的那一行已经落库（带 Agent / 输入）</li>
 *   <li>流式执行：订阅才开始，没人订阅的流不留一行永远"执行中"</li>
 *   <li>流被取消：按中断闭合（结果未知），既不是成功也不是失败</li>
 *   <li>模型报错：失败</li>
 * </ul>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class DefaultAgentExecutionEngineTraceTest {

    /** 脚本化模型：{@code hanging=true} 时回第一段文本后不结束（流被取消的场景） */
    static class ScriptedModel extends ChatModelBase {
        private final boolean hanging;

        ScriptedModel(boolean hanging) {
            this.hanging = hanging;
        }

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> msgs, List<ToolSchema> tools, GenerateOptions options) {
            ChatResponse text = new ChatResponse("t1",
                    List.<ContentBlock>of(TextBlock.builder().text("你好，我是助手").build()), null, Map.of(), null);
            Flux<ChatResponse> head = Flux.just(text);
            if (hanging) {
                return Flux.concat(head, Flux.never());
            }
            return Flux.concat(head, Flux.just(
                    new ChatResponse("t1", List.of(), new ChatUsage(3, 1, 4), Map.of(), "stop")));
        }

        @Override
        public String getModelName() {
            return "scripted-text";
        }
    }

    /** 记下每次落库看到的「状态:Agent:步骤数」；第一次看到"执行中"时放行闸门 */
    static final class RecordingSink implements TraceSink {
        final List<String> saved = new CopyOnWriteArrayList<>();
        final CountDownLatch runningRowSeen = new CountDownLatch(1);
        final AtomicReference<TraceContext> lastContext = new AtomicReference<>();

        @Override
        public void save(TraceContext ctx) {
            saved.add(ctx.getStatus() + ":" + ctx.getAgentName() + ":" + ctx.snapshotSteps().size());
            lastContext.set(ctx);
            if (TraceContext.STATUS_RUNNING.equals(ctx.getStatus())) {
                runningRowSeen.countDown();
            }
        }

        /** 等到出现指定状态的落库，再多等一会收尾（收尾那笔是异步的，之后不该再有别的状态落库） */
        boolean awaitTerminal(String expectedStatus) throws InterruptedException {
            long deadline = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < deadline) {
                if (!saved.isEmpty() && saved.get(saved.size() - 1).startsWith(expectedStatus + ":")) {
                    Thread.sleep(300);
                    return true;
                }
                Thread.sleep(20);
            }
            return false;
        }
    }

    private RecordingSink sink;
    private ChatModelFactory chatModelFactory;
    private DefaultAgentExecutionEngine engine;
    private ExecutorService worker;

    @BeforeEach
    void setUp() {
        LuminaAgentProperties props = new LuminaAgentProperties();
        props.getLlm().setApiKey("test-key");
        PromptLoader promptLoader = mock(PromptLoader.class);
        when(promptLoader.resolveSystemPrompt(any(), any())).thenAnswer(inv -> inv.getArgument(0));
        chatModelFactory = mock(ChatModelFactory.class);
        LlmResilienceWrapper llmResilience = mock(LlmResilienceWrapper.class);
        engine = new DefaultAgentExecutionEngine(
                mock(ConfigLoader.class), promptLoader, new MemoryManager(), props, chatModelFactory,
                llmResilience, mock(ApplicationContext.class), null, null, null,
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), null, null);
        TraceCollector traceCollector = new TraceCollector(new com.fasterxml.jackson.databind.ObjectMapper());
        sink = new RecordingSink();
        ReflectionTestUtils.setField(traceCollector, "traceSink", sink);
        ReflectionTestUtils.setField(traceCollector, "liveProgress", true);
        ReflectionTestUtils.setField(traceCollector, "progressFlushIntervalMs", 0L);
        ReflectionTestUtils.setField(engine, "traceCollector", traceCollector);
        when(llmResilience.execute(anyString(), any())).thenAnswer(inv -> ((Supplier<?>) inv.getArgument(1)).get());
        useModel(false);
        worker = Executors.newCachedThreadPool();
        BaseContext.setTenantId(7L);
        BaseContext.setUserId(42L);
    }

    @AfterEach
    void tearDown() {
        worker.shutdownNow();
        BaseContext.clear();
    }

    private void useModel(boolean hanging) {
        when(chatModelFactory.create(any(), any(), any())).thenReturn(new ScriptedModel(hanging));
    }

    private static AgentConfig config() {
        AgentConfig config = new AgentConfig();
        config.setAgentId(1L);
        config.setAgentName("tester");
        config.setAgentType("ReAct");
        config.setPromptTemplate("You are a helper.");
        return config;
    }

    /** 在工作线程上执行（带租户上下文）：测试线程腾出手来观察落库 */
    private Future<ExecuteResult> executeSyncElsewhere() {
        return worker.submit(() -> {
            BaseContext.setTenantId(7L);
            BaseContext.setUserId(42L);
            try {
                return engine.executeSync("biz", "你好", config(), null);
            } finally {
                BaseContext.clear();
            }
        });
    }

    @Test
    void syncExecutionIsVisibleWhileTheModelIsStillGenerating() throws Exception {
        // 模型等"执行中"的那一行落库之后才返回
        CountDownLatch rowPersisted = new CountDownLatch(1);
        when(chatModelFactory.create(any(), any(), any())).thenReturn(new ScriptedModel(false) {
            @Override
            protected Flux<ChatResponse> doStream(List<Msg> msgs, List<ToolSchema> tools, GenerateOptions options) {
                return Flux.defer(() -> {
                    try {
                        rowPersisted.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return super.doStream(msgs, tools, options);
                });
            }
        });

        Future<ExecuteResult> future = executeSyncElsewhere();
        try {
            // 模型还没返回，执行中的那一行已经落库
            assertThat(sink.runningRowSeen.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(future.isDone()).isFalse();
            assertThat(sink.saved.get(0)).isEqualTo("RUNNING:tester:0");
            assertThat(sink.lastContext.get().getInputText()).isEqualTo("你好");
            assertThat(sink.lastContext.get().getStatus()).isEqualTo(TraceContext.STATUS_RUNNING);
        } finally {
            rowPersisted.countDown();
        }

        assertThat(future.get(30, TimeUnit.SECONDS).getSuccess()).isTrue();

        assertThat(sink.awaitTerminal("SUCCESS")).isTrue();
        // 先"执行中"、后成功：没有别的终态混进来
        assertThat(sink.saved.get(0)).startsWith("RUNNING:");
        assertThat(sink.saved.get(sink.saved.size() - 1)).startsWith("SUCCESS:tester:");
        assertThat(sink.saved).noneMatch(s -> s.startsWith("FAILED:") || s.startsWith("INTERRUPTED:"));
        assertThat(sink.lastContext.get().getOutputText()).isEqualTo("你好，我是助手");
    }

    @Test
    void aStreamNobodySubscribesToLeavesNoRow() throws Exception {
        engine.executeStream("biz", "你好", config(), "c-trace-1");

        Thread.sleep(300);
        assertThat(sink.saved).isEmpty();
    }

    @Test
    void aCancelledStreamClosesAsInterrupted() throws Exception {
        useModel(true);
        CountDownLatch completed = new CountDownLatch(1);
        AtomicReference<SignalType> termination = new AtomicReference<>();
        AtomicReference<Disposable> subscription = new AtomicReference<>();

        Flux<StreamChunk> flux = engine.executeStream("biz", "讲个长一点的故事", config(), "c-trace-2")
                .doFinally(termination::set)
                .doOnComplete(completed::countDown);
        worker.submit(() -> {
            BaseContext.setTenantId(7L);
            BaseContext.setUserId(42L);
            subscription.set(flux.subscribe(chunk -> { }, error -> { }));
        });

        // 订阅即开始执行：模型还在生成，执行中的那一行已经落库
        assertThat(sink.runningRowSeen.await(10, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(300);
        assertThat(subscription.get()).isNotNull();
        subscription.get().dispose();

        assertThat(sink.awaitTerminal("INTERRUPTED")).isTrue();
        assertThat(termination.get()).isEqualTo(SignalType.CANCEL);
        assertThat(completed.getCount()).isEqualTo(1L);
        assertThat(sink.lastContext.get().getOutputText()).contains("结果未知");
    }

    @Test
    void aCompletedStreamEndsAsSuccess() throws Exception {
        List<StreamChunk> chunks = engine.executeStream("biz", "你好", config(), "c-trace-3").collectList().block();

        assertThat(chunks).isNotEmpty();
        assertThat(sink.awaitTerminal("SUCCESS")).isTrue();
        // 流很快就结束：第一笔写落线程池时步骤可能已经记上了，能确定的是它写的是"执行中"
        assertThat(sink.saved.get(0)).startsWith("RUNNING:tester:");
        assertThat(sink.saved.get(sink.saved.size() - 1)).startsWith("SUCCESS:tester:");
        assertThat(sink.lastContext.get().getStatus()).isEqualTo(TraceContext.STATUS_SUCCESS);
    }

    @Test
    void theStartingThreadDoesNotKeepTheTraceOnceTheStreamIsAssembled() {
        TraceCollector collector = (TraceCollector) ReflectionTestUtils.getField(engine, "traceCollector");

        Flux<StreamChunk> stream = engine.executeStream("biz", "你好", config(), "c-trace-5");

        // 装配阶段从线程上读 Trace；方法返回之后它只走 Reactor Context，启动线程不再持有它——
        // 否则线程池线程会一直带着这次执行，之后落在它上面、又不在 Reactor Context 里的调用会被记到这次执行名下。
        // traceUuid 留到收尾：调用方在同一个线程上阻塞订阅时，工具调用 / 审计还靠它关联
        assertThat(collector.getCurrentContext()).isNull();
        assertThat(io.lumina.common.core.BaseContext.getTraceUuid()).isNotNull();

        assertThat(stream.collectList().block()).isNotEmpty();

        // 流在启动线程上收尾：只清属于这次 Trace 的绑定
        assertThat(io.lumina.common.core.BaseContext.getTraceUuid()).isNull();
        assertThat(collector.getCurrentContext()).isNull();
    }

    @Test
    void aModelFailureEndsAsFailedNotInterrupted() throws Exception {
        when(chatModelFactory.create(any(), any(), any())).thenReturn(new ScriptedModel(false) {
            @Override
            protected Flux<ChatResponse> doStream(List<Msg> msgs, List<ToolSchema> tools, GenerateOptions options) {
                return Flux.error(new RuntimeException("模型服务不可用"));
            }
        });

        ExecuteResult result = executeSyncElsewhere().get(30, TimeUnit.SECONDS);

        assertThat(result.getSuccess()).isFalse();
        assertThat(sink.awaitTerminal("FAILED")).isTrue();
        assertThat(sink.saved).noneMatch(s -> s.startsWith("INTERRUPTED:"));
    }
}
