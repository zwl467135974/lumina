package io.lumina.agent.tracing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.AgentBase;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.tool.ToolCallParam;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.journal.JournalMsgCodec;
import io.lumina.agent.journal.RunJournal;
import io.lumina.agent.journal.SessionEventRecord;
import io.lumina.agent.journal.SessionEventSink;
import io.lumina.agent.journal.SessionEventType;
import io.lumina.agent.journal.SessionRunInfo;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * LuminaTraceTracer 的会话事件日志挂载 单元测试
 *
 * <p>固定住：模型输入先落盘再调模型；流式分片累积成完整的助手消息入日志；写前日志落不了盘时工具不执行；
 * 子 Agent 的调用不入日志；没启用事件日志时 Tracer 行为不变。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class LuminaTraceTracerJournalTest {

    static final class RecordingSink implements SessionEventSink {
        final List<SessionEventRecord> events = new CopyOnWriteArrayList<>();
        final List<SessionRunInfo> runs = new CopyOnWriteArrayList<>();
        volatile java.util.function.Function<SessionEventRecord, RuntimeException> failOn = record -> null;

        @Override
        public int openRun(SessionRunInfo info) {
            runs.add(info);
            return runs.size();
        }

        @Override
        public void append(SessionRunInfo info, List<SessionEventRecord> records) {
            for (SessionEventRecord record : records) {
                RuntimeException failure = failOn.apply(record);
                if (failure != null) {
                    throw failure;
                }
                events.add(record);
            }
        }

        List<String> types() {
            return events.stream().map(SessionEventRecord::type).toList();
        }
    }

    private final ObjectMapper mapper = new ObjectMapper();
    private RecordingSink sink;
    private TraceCollector collector;
    private LuminaTraceTracer tracer;

    @BeforeEach
    void setUp() {
        collector = new TraceCollector(mapper);
        tracer = new LuminaTraceTracer(collector);
        BaseContext.setTenantId(7L);
        BaseContext.setUserId(42L);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private TraceCollector withJournal() {
        sink = new RecordingSink();
        ReflectionTestUtils.setField(collector, "sessionEventSink", sink);
        ReflectionTestUtils.setField(collector, "agentProperties", new LuminaAgentProperties());
        return collector;
    }

    private static TraceContext trace(TraceCollector collector, String agentName) {
        TraceContext ctx = collector.startTrace(agentName);
        ctx.setAgentId(3L);
        ctx.setAgentType("react");
        ctx.setInputText("你好");
        ctx.setConversationUuid("conv-1");
        ctx.setTaskUuid("task-1");
        return ctx;
    }

    private static ChatResponse chunk(String text) {
        return new ChatResponse("resp-1", List.<ContentBlock>of(TextBlock.builder().text(text).build()), null, Map.of(), null);
    }

    private static ChatResponse lastChunk(String text) {
        return new ChatResponse("resp-1", List.<ContentBlock>of(TextBlock.builder().text(text).build()),
                new ChatUsage(4, 2, 6), Map.of(), "stop");
    }

    /** 只有个名字的 Agent：Tracer 只读 getName() */
    private static AgentBase agent(String name) {
        return new AgentBase(name) {
            @Override
            protected Mono<Msg> doCall(List<Msg> messages) {
                return Mono.empty();
            }

            @Override
            protected Mono<Msg> handleInterrupt(io.agentscope.core.interruption.InterruptContext context, Msg... messages) {
                return Mono.empty();
            }
        };
    }

    private static ToolCallParam param(String id, String tool) {
        return ToolCallParam.builder().toolUseBlock(new ToolUseBlock(id, tool, Map.of("q", "x")))
                .input(Map.of("q", "x")).build();
    }

    private static ToolResultBlock result(String id) {
        return new ToolResultBlock(id, "tool", List.<ContentBlock>of(TextBlock.builder().text("ok").build()));
    }

    @Test
    void modelInputIsDurableBeforeTheModelIsCalledAndStreamingChunksBecomeOneAssistantMessage() throws Exception {
        TraceContext ctx = trace(withJournal(), "main");
        List<Msg> inputs = List.of(Msg.builder().role(MsgRole.USER).textContent("你好").build());
        AtomicInteger modelCalls = new AtomicInteger();

        Flux<ChatResponse> traced = tracer.callModel(null, inputs, List.of(), null, () -> {
            modelCalls.incrementAndGet();
            // 走到这里时模型输入已经落盘
            assertThat(sink.types()).contains(SessionEventType.MODEL_INPUT);
            return Flux.just(chunk("你"), chunk("好"), lastChunk("！"));
        }).contextWrite(view -> view.put(TraceContext.KEY, ctx));

        assertThat(traced.collectList().block()).hasSize(3);
        await(() -> sink.types().contains(SessionEventType.MODEL_CALL_FINISHED));

        assertThat(modelCalls).hasValue(1);
        assertThat(sink.types()).containsExactly(
                SessionEventType.RUN_STARTED, SessionEventType.MODEL_INPUT, SessionEventType.MODEL_CALL_FINISHED);
        // 归属来自 Trace 上下文：Turn = 任务 UUID（异步任务），Run = Trace UUID
        SessionRunInfo run = sink.runs.get(0);
        assertThat(run.turnId()).isEqualTo("task-1");
        assertThat(run.runId()).isEqualTo(ctx.getTraceUuid());
        assertThat(run.tenantId()).isEqualTo(7L);
        assertThat(run.userId()).isEqualTo(42L);
        assertThat(run.agentId()).isEqualTo(3L);
        JsonNode finished = mapper.readTree(sink.events.get(2).payload());
        assertThat(finished.path("message").get("blocks").get(0).get("text").asText()).isEqualTo("你好！");
        assertThat(finished.path("finishReason").asText()).isEqualTo("stop");
        assertThat(finished.path("usage").path("total").asInt()).isEqualTo(6);
    }

    @Test
    void aToolWhoseIntentCannotBeLoggedIsNotExecuted() {
        TraceContext ctx = trace(withJournal(), "main");
        sink.failOn = record -> record.type().equals(SessionEventType.TOOL_CALL_STARTED)
                ? new IllegalStateException("db down") : null;
        AtomicInteger executions = new AtomicInteger();

        Mono<ToolResultBlock> traced = tracer.callTool(null, param("call_1", "sendEmail"), () -> {
            executions.incrementAndGet();
            return Mono.just(result("call_1"));
        }).contextWrite(view -> view.put(TraceContext.KEY, ctx));

        assertThatThrownBy(() -> traced.block()).isInstanceOf(RunJournal.WriteAheadFailed.class);

        assertThat(executions).hasValue(0);
        assertThat(sink.types()).doesNotContain(SessionEventType.TOOL_CALL_STARTED);
    }

    @Test
    void aSuccessfulToolCallWritesIntentThenResult() throws Exception {
        TraceContext ctx = trace(withJournal(), "main");

        Mono<ToolResultBlock> traced = tracer.callTool(null, param("call_1", "tool"), () -> Mono.just(result("call_1")))
                .contextWrite(view -> view.put(TraceContext.KEY, ctx));

        assertThat(traced.block()).isNotNull();
        await(() -> sink.types().contains(SessionEventType.TOOL_CALL_FINISHED));

        assertThat(sink.types()).containsExactly(
                SessionEventType.RUN_STARTED, SessionEventType.TOOL_CALL_STARTED, SessionEventType.TOOL_CALL_FINISHED);
        JsonNode intent = mapper.readTree(sink.events.get(1).payload());
        assertThat(intent.path("toolName").asText()).isEqualTo("tool");
        assertThat(intent.path("input").path("q").asText()).isEqualTo("x");
        assertThat(sink.events.get(1).toolCallId()).isEqualTo("call_1");
        // 推理链步骤与工具用量照旧记录
        assertThat(ctx.getSteps()).hasSize(1);
    }

    @Test
    void nestedAgentsDoNotWriteToTheJournal() {
        TraceContext ctx = trace(withJournal(), "main");
        AgentBase main = agent("main");
        AgentBase planner = agent("planner");

        // 主 Agent 的调用链里再进一个子 Agent，子 Agent 里调模型：这次模型调用不入日志
        Mono<Msg> call = tracer.callAgent(main, List.of(), () -> tracer.callAgent(planner, List.of(), () ->
                tracer.callModel(null, List.of(Msg.builder().role(MsgRole.USER).textContent("x").build()),
                        List.of(), null, () -> Flux.just(lastChunk("plan")))
                        .then(Mono.just(Msg.builder().role(MsgRole.ASSISTANT).textContent("done").build()))))
                .contextWrite(view -> view.put(TraceContext.KEY, ctx));

        assertThat(call.block()).isNotNull();
        await(() -> sink.types().contains(SessionEventType.RUN_STARTED));

        // 只有主 Agent 进入时的 RUN_STARTED；子 Agent 的模型输入没有落盘
        assertThat(sink.types()).containsExactly(SessionEventType.RUN_STARTED);
    }

    @Test
    void anAgentEnteringThroughTheThreadLocalFallbackIsNeverTheMainAgent() {
        TraceContext ctx = trace(withJournal(), "main");
        // 内部 LLM 调用（复杂度路由等）：同一个线程、ThreadLocal 上是引擎的 Trace，但没有 Reactor Context，
        // 而且先于主 Agent 发生——不能被绑定成主 Agent，它的模型调用也不入日志
        Mono<Msg> internal = tracer.callAgent(agent("InternalLlm-complexity-router"), List.of(), () ->
                tracer.callModel(null, List.of(Msg.builder().role(MsgRole.USER).textContent("classify").build()),
                                List.of(), null, () -> Flux.just(lastChunk("SIMPLE")))
                        .then(Mono.just(Msg.builder().role(MsgRole.ASSISTANT).textContent("SIMPLE").build())));
        internal.block();
        assertThat(sink.events).isEmpty();

        // 主 Agent：引擎经 Reactor Context 交接 Trace
        Mono<Msg> main = tracer.callAgent(agent("main"), List.of(),
                () -> Mono.just(Msg.builder().role(MsgRole.ASSISTANT).textContent("done").build()))
                .contextWrite(view -> view.put(TraceContext.KEY, ctx));
        main.block();
        await(() -> sink.types().contains(SessionEventType.RUN_STARTED));

        assertThat(sink.types()).containsExactly(SessionEventType.RUN_STARTED);
    }

    @Test
    void withoutAJournalTheTracerBehavesAsBefore() {
        TraceContext ctx = trace(collector, "main");
        AtomicInteger executions = new AtomicInteger();

        Mono<ToolResultBlock> traced = tracer.callTool(null, param("call_1", "tool"), () -> {
            executions.incrementAndGet();
            return Mono.just(result("call_1"));
        }).contextWrite(view -> view.put(TraceContext.KEY, ctx));

        assertThat(traced.block()).isNotNull();

        assertThat(executions).hasValue(1);
        assertThat(ctx.getJournal()).isNull();
        assertThat(collector.isJournalEnabled()).isFalse();
    }

    @Test
    void journalCodecReadsBackWhatTheRunJournalWrites() {
        withJournal();
        JournalMsgCodec codec = collector.journalCodec();

        List<Msg> restored = codec.fromJson(codec.toJson(List.of(
                Msg.builder().role(MsgRole.USER).textContent("往返").build())));

        assertThat(restored.get(0).getTextContent()).isEqualTo("往返");
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 5_000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
