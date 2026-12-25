package io.lumina.agent.engine;

import io.agentscope.core.message.Msg;
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Optional;

/**
 * Agent 类型执行器：一种 agentType 的执行方式
 *
 * <p>新增一种 Agent 类型 = 实现本接口并登记到 {@link AgentTypeRegistry}，不需要改执行引擎；同步与
 * 流式两条路径共用同一张注册表，不会再出现"同步路径认、流式路径静默按 ReAct 跑"的分叉。
 *
 * <p>只实现 {@link #execute} 的类型自动获得流式形态：在工作线程上同步执行，最终回复作为一个
 * FINAL 分片整段到达（{@link #stream} 的默认实现）。需要过程增量的类型自己覆写 {@link #stream}。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface AgentTypeHandler {

    /**
     * 模型没有给出任何文本时给调用方的占位语义（与同步执行结果一致）
     */
    String EMPTY_RESPONSE_TEXT = "Agent 执行完成，但未返回有效响应";

    /**
     * 注册名（不区分大小写）；内置：react（默认）/ planandexecute / multiagent
     */
    String type();

    /**
     * 同步执行：阻塞到拿到最终回复
     *
     * @param config   Agent 配置
     * @param messages 本次执行的输入（系统提示与对话消息已分离，见引擎的 ModelInput）
     * @param runtime  受治理的运行时能力（模型 / 工具集 / 调用）
     * @return 最终回复
     */
    Msg execute(AgentConfig config, List<Msg> messages, AgentRuntime runtime);

    /**
     * 流式执行
     *
     * <p>默认实现：在工作线程上执行 {@link #execute}，回复整段作为一个 FINAL 分片到达。
     *
     * @param userPrompt 用户本次的原始请求（需要把它与历史分开处理的类型用；可从 messages 里取最后一个 USER）
     */
    default Flux<StreamChunk> stream(AgentConfig config, List<Msg> messages, String userPrompt,
                                     AgentRuntime runtime) {
        return Mono.deferContextual(ctxView -> {
                    // 同步执行落在工作线程上：把这次执行的 Trace 带过去。实现里用 agent.call().block() 另起 Reactor 链的
                    //（多 Agent 的主管、规划器这类编排）只能从线程上读到 Trace，不带的话编排里的模型调用一条都记不到
                    io.lumina.agent.tracing.TraceContext trace =
                            ctxView.getOrDefault(io.lumina.agent.tracing.TraceContext.KEY, null);
                    return Mono.fromCallable(() -> Optional.ofNullable(
                                    io.lumina.agent.tracing.TraceCollector.withCurrentContext(
                                            trace, () -> execute(config, messages, runtime))))
                            .subscribeOn(Schedulers.boundedElastic());
                })
                .flatMapMany(response -> response.map(AgentTypeHandler::toFinalChunks)
                        // Mono.fromCallable 对 null 的语义是"没有值"：空回复要显式转成错误，否则是一个静默的空流
                        .orElseGet(() -> Flux.error(new BusinessException(ErrorCode.AGENT_EXECUTE_FAILED,
                                "LLM 返回空响应，请检查 API Key 和模型配置"))));
    }

    /**
     * 同步执行的回复 → 流式分片：一个 FINAL（最后一个分片，带 Token 用量）
     */
    static Flux<StreamChunk> toFinalChunks(Msg response) {
        String text = response.getTextContent() != null ? response.getTextContent() : EMPTY_RESPONSE_TEXT;
        return Flux.just(new StreamChunk(StreamEventType.FINAL, text, true,
                ExecuteResult.TokenUsage.of(response)));
    }
}
