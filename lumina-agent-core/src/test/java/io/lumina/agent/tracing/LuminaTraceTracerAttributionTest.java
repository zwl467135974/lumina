package io.lumina.agent.tracing;

import io.agentscope.core.agent.AgentBase;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolCallParam;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * LuminaTraceTracer 的成本归因 单元测试
 *
 * <p>固定住：每一步记下"是谁发起的"（主 Agent / 子 Agent / 内部 LLM 调用）、用的哪个模型与协议、
 * 缓存命中 token、工具入参与结果的完整字符数与成败。成本账本按这些字段归因计价。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class LuminaTraceTracerAttributionTest {

    private TraceCollector collector;
    private LuminaTraceTracer tracer;
    private TraceContext ctx;
    private final FakeModel model = new FakeModel("deepseek-v4");

    /** 只有个名字、只会返回模型名的模型：Tracer 只读 getModelName() */
    static final class FakeModel extends ChatModelBase {
        private final String name;

        FakeModel(String name) {
            this.name = name;
        }

        @Override
        public String getModelName() {
            return name;
        }

        @Override
        protected Flux<ChatResponse> doStream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
            return Flux.empty();
        }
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

    private static Msg reply() {
        return Msg.builder().role(MsgRole.ASSISTANT).textContent("ok").build();
    }

    private static ChatResponse lastChunk(int input, int output, int cached) {
        return new ChatResponse("resp-1", List.<ContentBlock>of(TextBlock.builder().text("好的").build()),
                ChatUsage.builder().inputTokens(input).outputTokens(output).cachedTokens(cached).time(0.1).build(),
                Map.of(), "stop");
    }

    private static ToolCallParam param(String tool, Map<String, Object> input) {
        return ToolCallParam.builder().toolUseBlock(new ToolUseBlock("call-1", tool, input)).input(input).build();
    }

    private static ToolResultBlock result(String text) {
        return new ToolResultBlock("call-1", "tool", List.<ContentBlock>of(TextBlock.builder().text(text).build()));
    }

    @BeforeEach
    void setUp() {
        collector = new TraceCollector(new ObjectMapper());
        tracer = new LuminaTraceTracer(collector, m -> m == model ? "openai" : null);
        ctx = collector.startTrace("主 Agent");
        ctx.setAgentId(3L);
        ctx.setAgentType("MultiAgent");
    }

    private Flux<ChatResponse> modelCallInAgent(AgentBase agent) {
        List<Msg> inputs = List.of(Msg.builder().role(MsgRole.USER).textContent("你好").build());
        Flux<ChatResponse> call = tracer.callAgent(agent, inputs, () ->
                        tracer.callModel(model, inputs, List.of(), null, () -> Flux.just(lastChunk(1200, 300, 800)))
                                .then(Mono.just(reply())))
                .flatMapMany(ignored -> Flux.<ChatResponse>empty());
        return call.contextWrite(view -> view.put(TraceContext.KEY, ctx));
    }

    private Mono<ToolResultBlock> toolCallInAgent(AgentBase agent, String tool, Mono<ToolResultBlock> outcome) {
        List<Msg> inputs = List.of(Msg.builder().role(MsgRole.USER).textContent("你好").build());
        Mono<ToolResultBlock> call = tracer.callAgent(agent, inputs,
                        () -> tracer.callTool(null, param(tool, Map.of("q", "x")), () -> outcome)
                                .then(Mono.just(reply())))
                .flatMap(ignored -> Mono.<ToolResultBlock>empty());
        return call.contextWrite(view -> view.put(TraceContext.KEY, ctx));
    }

    @Test
    void modelStepCarriesActorModelProviderAndCachedTokens() {
        modelCallInAgent(agent("市场专家")).blockLast();

        assertThat(ctx.snapshotSteps()).hasSize(1);
        TraceStep step = ctx.getSteps().get(0);
        // 没有事件日志的 Trace 上，经 Reactor Context 进来的嵌套 Agent 记为子 Agent
        assertThat(step.getActorType()).isEqualTo(TraceStep.ACTOR_SUB_AGENT);
        assertThat(step.getActor()).isEqualTo("市场专家");
        assertThat(step.getModel()).isEqualTo("deepseek-v4");
        assertThat(step.getProvider()).isEqualTo("openai");
        assertThat(step.getPromptTokens()).isEqualTo(1200);
        assertThat(step.getCompletionTokens()).isEqualTo(300);
        assertThat(step.getCachedTokens()).isEqualTo(800);
    }

    @Test
    void modelStepWithoutCacheReportHasNoCachedTokens() {
        List<Msg> inputs = List.of(Msg.builder().role(MsgRole.USER).textContent("你好").build());
        tracer.callModel(model, inputs, List.of(), null, () -> Flux.just(lastChunk(10, 5, 0)))
                .contextWrite(view -> view.put(TraceContext.KEY, ctx))
                .blockLast();

        assertThat(ctx.getSteps().get(0).getCachedTokens()).isNull();
    }

    @Test
    void modelStepOutsideAnyAgentDefaultsToMainAgent() {
        List<Msg> inputs = List.of(Msg.builder().role(MsgRole.USER).textContent("你好").build());
        tracer.callModel(model, inputs, List.of(), null, () -> Flux.just(lastChunk(10, 5, 0)))
                .contextWrite(view -> view.put(TraceContext.KEY, ctx))
                .blockLast();

        TraceStep step = ctx.getSteps().get(0);
        assertThat(step.getActorType()).isEqualTo(TraceStep.ACTOR_MAIN);
        // 执行者名称回落到归属 Agent
        assertThat(step.getActor()).isEqualTo("主 Agent");
    }

    @Test
    void nestedCallsOnInternalLlmTraceAreInternal() {
        ctx.setAgentType(TraceContext.AGENT_TYPE_INTERNAL_LLM);
        ctx.setAgentName("internal_llm:complexity-router");

        modelCallInAgent(agent("InternalLlm-complexity-router")).blockLast();

        TraceStep step = ctx.getSteps().get(0);
        assertThat(step.getActorType()).isEqualTo(TraceStep.ACTOR_INTERNAL_LLM);
        assertThat(step.getActor()).isEqualTo("InternalLlm-complexity-router");
    }

    @Test
    void toolStepCarriesCallerToolNameUntruncatedCharsAndSuccess() {
        String bigResult = "结".repeat(2000);
        toolCallInAgent(agent("市场专家"), "webSearch", Mono.just(result(bigResult))).block();

        TraceStep step = ctx.getSteps().get(0);
        assertThat(step.getType()).isEqualTo("TOOL_CALL");
        assertThat(step.getToolName()).isEqualTo("webSearch");
        assertThat(step.getActorType()).isEqualTo(TraceStep.ACTOR_SUB_AGENT);
        assertThat(step.getActor()).isEqualTo("市场专家");
        assertThat(step.getOutput()).hasSize(503);
        // 截断前的完整字符数：账本按它估算这次调用占用多少上下文
        assertThat(step.getInputChars()).isEqualTo(Map.of("q", "x").toString().length());
        assertThat(step.getOutputChars()).isEqualTo(2000);
        assertThat(step.getSuccess()).isTrue();
    }

    @Test
    void failedToolCallIsRecordedAsUnsuccessful() {
        // 失败照常向上抛（执行方决定怎么处理），但这一步留在推理链与账本里
        assertThatThrownBy(() -> toolCallInAgent(agent("执行器"), "httpRequest",
                Mono.error(new IllegalStateException("连接超时"))).block())
                .isInstanceOf(IllegalStateException.class).hasMessage("连接超时");

        assertThat(ctx.snapshotSteps()).hasSize(1);
        TraceStep step = ctx.getSteps().get(0);
        assertThat(step.getToolName()).isEqualTo("httpRequest");
        assertThat(step.getSuccess()).isFalse();
        assertThat(step.getOutputChars()).isZero();
        assertThat(step.getOutput()).isEqualTo("连接超时");
    }

    @Test
    void stepsStaySerializableWithNewFields() throws Exception {
        modelCallInAgent(agent("市场专家")).blockLast();
        toolCallInAgent(agent("市场专家"), "webSearch", Mono.just(result("ok"))).block();

        String json = new ObjectMapper().writeValueAsString(ctx.snapshotSteps());
        assertThat(json).contains("\"actorType\":\"SUB_AGENT\"").contains("\"actor\":\"市场专家\"")
                .contains("\"model\":\"deepseek-v4\"").contains("\"provider\":\"openai\"")
                .contains("\"cachedTokens\":800").contains("\"toolName\":\"webSearch\"")
                .contains("\"inputChars\":").contains("\"outputChars\":2").contains("\"success\":true")
                // 结果本身，不是结果块列表的 toString
                .contains("\"output\":\"ok\"")
                // 开始时间戳只是内部计时用，不进 steps JSON
                .doesNotContain("startTimestamp");

        // 旧数据（没有这些字段、还带着开始时间戳）读回来是新字段为 null，不影响推理链页
        List<TraceStep> legacy = new ObjectMapper().readValue(
                "[{\"seq\":1,\"type\":\"REASONING\",\"name\":\"LLM 推理\",\"promptTokens\":10,\"completionTokens\":5,"
                        + "\"startTimestamp\":1798160855505}]",
                new ObjectMapper().getTypeFactory().constructCollectionType(List.class, TraceStep.class));
        assertThat(legacy).hasSize(1);
        assertThat(legacy.get(0).getActorType()).isNull();
        assertThat(legacy.get(0).getModel()).isNull();
        assertThat(legacy.get(0).getPromptTokens()).isEqualTo(10);
    }

    @Test
    void traceCreatedByTracerItselfAttributesToMainAgent() {
        // 引擎没有启动 Trace（独立 SDK 调用）：Tracer 自己建一条，模型调用记在建它的 Agent 名下
        collector.clearCurrentContext();
        List<Msg> inputs = List.of(Msg.builder().role(MsgRole.USER).textContent("你好").build());
        Flux<ChatResponse> call = tracer.callAgent(agent("独立 Agent"), inputs, () ->
                        tracer.callModel(model, inputs, List.of(), null, () -> Flux.just(lastChunk(10, 5, 0)))
                                .then(Mono.just(reply())))
                .flatMapMany(ignored -> Flux.<ChatResponse>empty());
        try {
            call.blockLast();

            TraceContext created = collector.getCurrentContext();
            assertThat(created).isNotNull();
            assertThat(created.getAgentName()).isEqualTo("独立 Agent");
            TraceStep step = created.getSteps().get(0);
            assertThat(step.getActorType()).isEqualTo(TraceStep.ACTOR_MAIN);
            assertThat(step.getActor()).isEqualTo("独立 Agent");
        } finally {
            collector.clearCurrentContext();
        }
    }

    @Test
    void withoutTheEventJournalTheAgentNamedLikeTheTraceIsTheMainAgent() {
        // 事件日志关闭时没有 RunJournal.agentEntered：与这次执行的归属 Agent 同名的是主 Agent
        //（此前一律记成子 Agent，费用构成的"主 Agent / 子 Agent"就分错了）
        modelCallInAgent(agent("主 Agent")).blockLast();

        TraceStep step = ctx.getSteps().get(0);
        assertThat(step.getActorType()).isEqualTo(TraceStep.ACTOR_MAIN);
        assertThat(step.getActor()).isEqualTo("主 Agent");
    }

    @Test
    void orchestratedSubAgentIsBookedAsSubAgentEvenWhenItWouldPassAsTheMainAgent() {
        // Plan-Execute 的组合流：执行器 / 汇总在主链里经 Reactor Context 进入，编排器给它们打上子 Agent 的记号
        List<Msg> inputs = List.of(Msg.builder().role(MsgRole.USER).textContent("你好").build());
        Flux<ChatResponse> call = tracer.callAgent(agent("主 Agent"), inputs, () ->
                        tracer.callModel(model, inputs, List.of(), null, () -> Flux.just(lastChunk(10, 5, 0)))
                                .then(Mono.just(reply())))
                .flatMapMany(ignored -> Flux.<ChatResponse>empty());

        call.contextWrite(view -> view.put(TraceContext.KEY, ctx)
                        .put(LuminaTraceTracer.ORCHESTRATED_SUB_AGENT, true))
                .blockLast();

        TraceStep step = ctx.getSteps().get(0);
        assertThat(step.getActorType()).isEqualTo(TraceStep.ACTOR_SUB_AGENT);
        assertThat(step.getActor()).isEqualTo("主 Agent");
    }
}
