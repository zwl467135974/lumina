package io.lumina.agent.tracing;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tracing.TracerRegistry;
import io.lumina.agent.config.LuminaAgentProperties;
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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实 ReActAgent 循环（脚本化模型 + 假工具）下的事件日志
 *
 * <p>Tracer 挂在 SDK 的 TracerRegistry 上，走 SDK 自己的调用路径——"直接调 Tracer 方法"的单元测试
 * 看不到这条路径上的漏记。固定住：一次带工具调用的执行落成完整的事件序列；与主 Agent 共用同一个 Trace、
 * 且先于主 Agent 进入的内部 LLM 调用（复杂度路由）不会被当成主 Agent。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ReActLoopJournalTest {

    /** 一次"模型要调工具 → 工具执行 → 模型给最终答复"的执行应落成的事件序列 */
    static final List<String> TOOL_LOOP = List.of(
            SessionEventType.RUN_STARTED, SessionEventType.MODEL_INPUT, SessionEventType.MODEL_CALL_FINISHED,
            SessionEventType.TOOL_CALL_STARTED, SessionEventType.TOOL_CALL_FINISHED, SessionEventType.CHECKPOINT,
            SessionEventType.MODEL_INPUT, SessionEventType.MODEL_CALL_FINISHED, SessionEventType.CHECKPOINT,
            SessionEventType.RUN_FINISHED);

    static final class RecordingSink implements SessionEventSink {
        final List<SessionEventRecord> events = new CopyOnWriteArrayList<>();

        @Override
        public int openRun(SessionRunInfo info) {
            return 1;
        }

        @Override
        public void append(SessionRunInfo info, List<SessionEventRecord> records) {
            events.addAll(records);
        }

        List<String> types() {
            return events.stream().map(SessionEventRecord::type).toList();
        }
    }

    /** 脚本化模型：第 1 次调用要一个工具，第 2 次调用给最终文本；记下每次调用拿到的工具清单 */
    static final class ScriptedModel extends ChatModelBase {
        final AtomicInteger calls = new AtomicInteger();
        final List<List<String>> toolsSeen = new CopyOnWriteArrayList<>();
        private final String toolName;

        ScriptedModel(String toolName) {
            this.toolName = toolName;
        }

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> msgs, List<ToolSchema> tools, GenerateOptions options) {
            toolsSeen.add(tools == null ? List.of() : tools.stream().map(ToolSchema::getName).toList());
            if (calls.getAndIncrement() == 0) {
                return Flux.just(
                        new ChatResponse("r1", List.<ContentBlock>of(new ToolUseBlock("call-1", toolName, Map.of("x", "1"))),
                                null, Map.of(), null),
                        new ChatResponse("r1", List.of(), new ChatUsage(10, 5, 15), Map.of(), "tool-calls"));
            }
            return Flux.just(
                    new ChatResponse("r2", List.<ContentBlock>of(TextBlock.builder().text("done").build()), null, Map.of(), null),
                    new ChatResponse("r2", List.of(), new ChatUsage(20, 3, 23), Map.of(), "stop"));
        }

        @Override
        public String getModelName() {
            return "scripted";
        }
    }

    /** 只会回一段文本的模型（内部 LLM 调用用） */
    static final class TextModel extends ChatModelBase {
        @Override
        protected Flux<ChatResponse> doStream(List<Msg> msgs, List<ToolSchema> tools, GenerateOptions options) {
            return Flux.just(
                    new ChatResponse("t1", List.<ContentBlock>of(TextBlock.builder().text("SIMPLE").build()), null, Map.of(), null),
                    new ChatResponse("t1", List.of(), new ChatUsage(3, 1, 4), Map.of(), "stop"));
        }

        @Override
        public String getModelName() {
            return "scripted-text";
        }
    }

    /** 假工具：原样回显入参 */
    static AgentTool echoTool() {
        return new AgentTool() {
            @Override public String getName() { return "test.echo"; }
            @Override public String getDescription() { return "echo back"; }
            @Override public boolean isReadOnly() { return true; }
            @Override public Map<String, Object> getParameters() {
                return Map.of("type", "object", "properties", Map.of("x", Map.of("type", "string")), "required", List.of("x"));
            }
            @Override public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
                return Mono.just(new ToolResultBlock(param.getToolUseBlock().getId(), "test.echo",
                        List.<ContentBlock>of(TextBlock.builder().text("echo:" + param.getInput().get("x")).build()),
                        Map.of(), ToolResultState.SUCCESS));
            }
        };
    }

    private RecordingSink sink;
    private TraceCollector collector;

    @BeforeEach
    void setUp() {
        collector = new TraceCollector(new ObjectMapper());
        sink = new RecordingSink();
        ReflectionTestUtils.setField(collector, "sessionEventSink", sink);
        ReflectionTestUtils.setField(collector, "agentProperties", new LuminaAgentProperties());
        BaseContext.setTenantId(7L);
        BaseContext.setUserId(42L);
        TracerRegistry.register(new LuminaTraceTracer(collector));
        TracerRegistry.enableTracingHook();
    }

    @AfterEach
    void tearDown() {
        TracerRegistry.resetToNoop();
        TracerRegistry.disableTracingHook();
        BaseContext.clear();
    }

    /** 引擎在请求线程上启动 Trace（ThreadLocal） */
    private TraceContext startTrace() {
        TraceContext ctx = collector.startTrace("通用助手");
        ctx.setAgentId(3L);
        ctx.setAgentType("assistant");
        ctx.setInputText("调工具");
        return ctx;
    }

    private static ReActAgent agent(ChatModelBase model) {
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(echoTool());
        return ReActAgent.builder().name("通用助手").sysPrompt("你是助手").model(model).toolkit(toolkit).build();
    }

    private static List<Msg> messages(String text) {
        return List.of(Msg.builder().role(MsgRole.USER).textContent(text).build());
    }

    @Test
    void blockingCallJournalsTheWholeToolLoop() {
        ScriptedModel model = new ScriptedModel("test.echo");
        TraceContext ctx = startTrace();

        Msg response = agent(model).call(messages("调工具"))
                .contextWrite(c -> c.put(TraceContext.KEY, ctx))
                .block();
        collector.finishTrace(ctx);

        assertThat(response.getTextContent()).isEqualTo("done");
        assertThat(model.calls).hasValue(2);
        assertThat(model.toolsSeen).containsExactly(List.of("test.echo"), List.of("test.echo"));
        assertThat(sink.types()).isEqualTo(TOOL_LOOP);
    }

    @Test
    void streamEventsCallJournalsTheWholeToolLoop() {
        ScriptedModel model = new ScriptedModel("test.echo");
        TraceContext ctx = startTrace();

        List<AgentEvent> events = agent(model).streamEvents(messages("调工具"))
                .contextWrite(c -> c.put(TraceContext.KEY, ctx))
                .collectList().block();
        collector.finishTrace(ctx);

        assertThat(events).isNotEmpty();
        assertThat(model.calls).hasValue(2);
        assertThat(model.toolsSeen).containsExactly(List.of("test.echo"), List.of("test.echo"));
        assertThat(sink.types()).isEqualTo(TOOL_LOOP);
    }

    @Test
    void internalLlmCallThatEntersFirstIsNotMistakenForTheMainAgent() {
        ScriptedModel model = new ScriptedModel("test.echo");
        TraceContext ctx = startTrace();
        // 复杂度路由这类内部 LLM 调用：同一个请求线程（ThreadLocal 上是引擎的 Trace），没有 Reactor Context，
        // 并且先于主 Agent 发生。真实进程里它曾被当成主 Agent：事件日志里只有它的两次消息、没有工具
        ReActAgent router = ReActAgent.builder().name("InternalLlm-complexity-router").sysPrompt("判断复杂度")
                .model(new TextModel()).build();
        router.call(messages("判断这段任务的复杂度")).block();

        agent(model).call(messages("调工具"))
                .contextWrite(c -> c.put(TraceContext.KEY, ctx))
                .block();
        collector.finishTrace(ctx);

        assertThat(sink.types()).isEqualTo(TOOL_LOOP);
        assertThat(sink.events.stream().map(SessionEventRecord::payload))
                .noneMatch(payload -> payload.contains("判断这段任务的复杂度"));
        assertThat(sink.events.stream().map(SessionEventRecord::payload))
                .anyMatch(payload -> payload.contains("test.echo"));
    }

    @Test
    void traceCreatedByTheTracerItselfCarriesNoJournal() {
        // 没有引擎 Trace（ThreadLocal 与 Reactor Context 都没有）时 Tracer 自己建 Trace：这不是引擎交接过的执行，
        // 不挂事件日志——否则内部 LLM 调用会在这种线程上留下一个永远 RUNNING 的 Run
        ReActAgent orphan = ReActAgent.builder().name("InternalLlm-x").sysPrompt("x").model(new TextModel()).build();
        orphan.call(messages("classify")).block();

        assertThat(sink.events).isEmpty();
    }

    @Test
    void resumeGuardDeniesAnUnknownCallWithoutRunningIt() {
        ScriptedModel model = new ScriptedModel("test.echo");
        TraceContext ctx = startTrace();
        // 续跑：上一次执行里 test.echo({x:1}) 的结果未知，这次没有授权重试（readOnlyClassifier 未注入 → 不算只读工具）
        ctx.setResume(new io.lumina.agent.journal.ResumeContext("run-1", 9L,
                List.of(Msg.builder().role(MsgRole.USER).textContent("调工具").build()),
                List.of(new io.lumina.agent.journal.ResumeContext.DeniedCall("test.echo",
                        new ObjectMapper().valueToTree(Map.of("x", "1"))))));

        Msg response = agent(model).call(messages("调工具"))
                .contextWrite(c -> c.put(TraceContext.KEY, ctx))
                .block();
        collector.finishTrace(ctx);

        assertThat(response.getTextContent()).isEqualTo("done");
        // 续跑的 Run 以 RUN_RESUMED 开头；守卫拦在写前日志之前：没有 TOOL_CALL_STARTED，工具没有真的执行
        assertThat(sink.types()).containsExactly(
                SessionEventType.RUN_RESUMED, SessionEventType.MODEL_INPUT, SessionEventType.MODEL_CALL_FINISHED,
                SessionEventType.TOOL_CALL_FINISHED, SessionEventType.CHECKPOINT,
                SessionEventType.MODEL_INPUT, SessionEventType.MODEL_CALL_FINISHED, SessionEventType.CHECKPOINT,
                SessionEventType.RUN_FINISHED);
        assertThat(sink.events.stream().map(SessionEventRecord::payload)).noneMatch(p -> p.contains("echo:1"));
        SessionEventRecord refused = sink.events.stream()
                .filter(e -> e.type().equals(SessionEventType.TOOL_CALL_FINISHED)).findFirst().orElseThrow();
        assertThat(refused.payload()).contains("\"state\":\"DENIED\"").contains("\"executed\":false");
        // 模型第二轮看到的是守卫的拒绝结果
        assertThat(sink.events.stream().map(SessionEventRecord::payload))
                .anyMatch(p -> p.contains("续跑守卫"));
    }
}
