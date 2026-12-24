package io.lumina.agent.tracing;

import io.agentscope.core.agent.AgentBase;
import io.agentscope.core.agent.accumulator.ReasoningContext;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tracing.Tracer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Lumina 推理链 Tracer 实现
 *
 * <p>通过 {@code TracerRegistry.register()} 全局注册后，
 * 自动拦截 AgentScope 所有 Agent/Model/Tool 调用，采集推理链步骤。
 *
 * <p><b>上下文传递机制</b>：AgentScope 2.0 基于 Reactor 响应式链，
 * callModel/callTool 可能在不同线程执行。因此 TraceContext 必须通过
 * Reactor Context（{@code contextWrite}/{@code deferContextual}）传递，
 * 而非 ThreadLocal。
 *
 * <p>流程：
 * <ol>
 *   <li>{@link #callAgent} 创建 TraceContext，通过 contextWrite 写入 Reactor Context</li>
 *   <li>{@link #callModel}/{@link #callTool} 通过 deferContextual 从 Reactor Context 读取</li>
 * </ol>
 *
 * <p><b>会话事件日志</b>（v3.15）：TraceContext 上挂了 {@link io.lumina.agent.journal.RunJournal} 时，
 * 同一批边界同时是事件日志的采集点——模型输入（{@code callModel} 入口，落盘后才调用模型）、
 * 模型输出（流式分片累积成完整助手消息）、工具调用意图（写前日志，落不了盘就不执行）与结果。
 * 只记主 Agent：主 Agent 是引擎经 Reactor Context 交接 Trace 的那一次调用；经 ThreadLocal 兜底进入的
 * （内部 LLM 调用、子 Agent——多 Agent、PlanAndExecute 的规划 / 执行器）与子 Agent 的子树都不入事件日志。
 * 内部 LLM 调用与主 Agent 共用同一个执行 Trace，且可能先于主 Agent 进入，所以不能按"谁先进入"判定。
 *
 * @author Lumina Team
 * @since 3.7.0
 */
@Slf4j
@RequiredArgsConstructor
public class LuminaTraceTracer implements Tracer {

    /** Reactor Context 里的标记：这棵子树属于子 Agent，模型 / 工具调用不入事件日志 */
    static final String NESTED_AGENT = "lumina.journal.nested-agent";

    private final TraceCollector collector;

    // ==================== Agent 调用（创建 trace root）====================

    @Override
    public Mono<Msg> callAgent(AgentBase agent, List<Msg> inputs, Supplier<Mono<Msg>> next) {
        // 从 Reactor Context 取引擎层注入的 TraceContext
        return Mono.deferContextual(ctxView -> {
            TraceContext fromReactor = ctxView.getOrDefault(TraceContext.KEY, null);

            // Reactor Context 没有时，先查 ThreadLocal（PlanExecuteAgent 内部 .block() 同线程场景）
            TraceContext ctx = fromReactor != null ? fromReactor : collector.getCurrentContext();

            if (ctx == null) {
                // 兜底：引擎未启动 trace 且 ThreadLocal 也无（如独立 SDK 调用），Tracer 自行创建 Trace。
                // 事件日志只属于引擎交接过的执行：这里创建的 Trace 不挂事件日志（否则内部 LLM 调用会在没有
                // 引擎 Trace 的线程上留下一个永远 RUNNING 的 Run）
                TraceContext newCtx = collector.startTrace(agent.getName());
                newCtx.setInputText(extractUserInput(inputs));
                newCtx.setJournal(null);
                return next.get()
                        .contextWrite(context -> context.put(TraceContext.KEY, newCtx));
            }

            // 补充 agent 名称（如果引擎未设置）
            if (ctx.getAgentName() == null) {
                ctx.setAgentName(agent.getName());
            }

            // 事件日志只记主 Agent。主 Agent = 引擎把 Trace 交给它的那一个——经 Reactor Context 进入
            // （引擎的 injectTraceContext / 流式的 contextWrite）。经 ThreadLocal 兜底进入的是同一个 Trace 上的
            // 其它调用：内部 LLM（复杂度路由、上下文摘要…）或编排里的子 Agent，它们可能先于主 Agent 进入，
            // 既不能当主 Agent，也不入事件日志
            io.lumina.agent.journal.RunJournal journal = journalOf(ctx, ctxView);
            boolean mainAgent = fromReactor != null && journal != null && journal.agentEntered(agent.getName());
            log.debug("tracer.callAgent: agent={}, fromReactor={}, journal={}, main={}",
                    agent.getName(), fromReactor != null, journal != null, mainAgent);

            // 将已有 TraceContext 写入 Reactor Context，供下游 callModel/callTool 读取
            // （覆盖 PlanExecuteAgent 内部 agent.call() 未 contextWrite 的场景）
            final TraceContext finalCtx = ctx;
            final boolean nested = !mainAgent;
            return next.get()
                    .contextWrite(context -> {
                        var written = context.put(TraceContext.KEY, finalCtx);
                        return nested ? written.put(NESTED_AGENT, true) : written;
                    });
        });
    }

    // ==================== LLM 调用（每轮 Reason）====================

    @Override
    public Flux<ChatResponse> callModel(
            io.agentscope.core.model.ChatModelBase model,
            List<Msg> inputs,
            List<io.agentscope.core.model.ToolSchema> tools,
            io.agentscope.core.model.GenerateOptions options,
            Supplier<Flux<ChatResponse>> next) {

        // 从 Reactor Context 取 TraceContext（callAgent 注入的）
        return Flux.deferContextual(ctxView -> {
            TraceContext ctx = ctxView.getOrDefault(TraceContext.KEY, null);
            // 在订阅时创建 step（记录 startTimestamp = LLM 调用实际开始时刻）
            TraceStep step = collector.startReasoningStep(ctx);

            // 模型输入先于模型调用落盘（增量编码）；落不了盘不拦调用，但这次 Run 不能用于续跑
            io.lumina.agent.journal.RunJournal journal = journalOf(ctx, ctxView);
            log.debug("tracer.callModel: model={}, inputs={}, tools={}, ctx={}, journal={}",
                    model != null ? model.getClass().getSimpleName() : null, inputs != null ? inputs.size() : null,
                    tools != null ? tools.size() : null, ctx != null, journal != null);
            if (journal != null) {
                journal.modelInput(inputs, tools);
            }
            ModelCallAccumulator accumulator = journal != null
                    ? new ModelCallAccumulator(ctx != null ? ctx.getAgentName() : null) : null;
            long startedAt = System.currentTimeMillis();

            return next.get()
                    .doOnNext(response -> {
                        if (ctx == null || step == null) return;
                        if (accumulator != null) {
                            accumulator.accept(response);
                        }
                        ChatUsage usage = response.getUsage();
                        if (usage != null && usage.getTotalTokens() > 0) {
                            // finish() 计算 now - startTimestamp = LLM 调用实际耗时
                            collector.finishReasoningStep(ctx, step,
                                    usage.getInputTokens(), usage.getOutputTokens());
                        }
                    })
                    .doOnComplete(() -> {
                        if (accumulator != null) {
                            journal.modelCallFinished(accumulator.finalMessage(), accumulator.usage(),
                                    accumulator.finishReason(), System.currentTimeMillis() - startedAt);
                        }
                    });
        });
    }

    // ==================== 工具调用（每轮 Act）====================

    @Override
    public Mono<ToolResultBlock> callTool(Toolkit toolkit, ToolCallParam param,
                                           Supplier<Mono<ToolResultBlock>> next) {
        long start = System.currentTimeMillis();

        // 提取工具名和入参
        String toolName = "unknown";
        String input = "";
        if (param.getToolUseBlock() != null) {
            toolName = param.getToolUseBlock().getName();
        }
        Map<String, Object> inputMap = param.getInput();
        if (inputMap != null && !inputMap.isEmpty()) {
            input = inputMap.toString();
        }

        final String finalToolName = toolName;
        final String finalInput = TraceStep.truncate(input, 500);

        // 从 Reactor Context 取 TraceContext
        return Mono.deferContextual(ctxView -> {
            TraceContext ctx = ctxView.getOrDefault(TraceContext.KEY, null);

            // 写前日志：调用意图落盘之后才执行；落不了盘（且不是可证明只读的工具）就不执行
            io.lumina.agent.journal.RunJournal journal = journalOf(ctx, ctxView);
            log.debug("tracer.callTool: tool={}, ctx={}, journal={}", finalToolName, ctx != null, journal != null);

            // 续跑守卫（C5）：上一次执行里结果未知的工具调用默认不重放——写前日志之前就拦下，这次不执行、
            // 不写意图，只记一条被守卫拒绝的结果（模型看得到）。可证明只读的工具没有副作用可丢，照常执行。
            // 入参与事件日志里存的同源（ToolUseBlock 的入参）：日志里存的就是它，守卫按它比对"是不是同一次调用"
            io.lumina.agent.journal.ResumeContext resume = ctx != null ? ctx.getResume() : null;
            if (resume != null && !resume.deniedCalls().isEmpty()
                    && !collector.isJournalWalExempt(ctx, finalToolName, param.getInput())) {
                Map<String, Object> guardInput = param.getToolUseBlock() != null && param.getToolUseBlock().getInput() != null
                        ? param.getToolUseBlock().getInput() : param.getInput();
                com.fasterxml.jackson.databind.JsonNode canonical =
                        collector.journalCodec().canonicalToolInput(guardInput);
                io.lumina.agent.journal.ResumeContext.DeniedCall denied = resume.deny(finalToolName, canonical);
                if (denied != null) {
                    ToolUseBlock deniedUse = param.getToolUseBlock();
                    String refusal = io.lumina.agent.journal.ResumeContext.DENIED_RESULT_TEXT;
                    log.info("续跑守卫拒绝结果未知的工具调用: tool={}, traceUuid={}", finalToolName, ctx.getTraceUuid());
                    if (journal != null) {
                        journal.toolCallRefused(deniedUse, "resume_guard", refusal);
                    }
                    collector.recordToolStep(ctx, finalToolName, finalInput, TraceStep.truncate(refusal, 500), 0);
                    return Mono.just(new ToolResultBlock(deniedUse != null ? deniedUse.getId() : null, finalToolName,
                            List.<ContentBlock>of(TextBlock.builder().text(refusal).build()),
                            Map.of("lumina_resume_guard", true), ToolResultState.DENIED));
                }
            }

            if (journal != null) {
                ToolUseBlock toolUse = param.getToolUseBlock();
                try {
                    journal.toolCallStarted(toolUse, collector.isJournalWalExempt(ctx, finalToolName, param.getInput()));
                } catch (io.lumina.agent.journal.RunJournal.WriteAheadFailed e) {
                    return Mono.error(e);
                }
            }
            final io.lumina.agent.journal.RunJournal finalJournal = journal;

            // 工具开始执行：已有的步骤立刻刷出去。等审批时执行就停在这里，
            // 推理链页要能看到"模型决定调这个工具"的那一步，而不是一直"等待第一步"
            collector.flushProgressNow(ctx);

            return next.get()
                    .doOnSuccess(result -> {
                        if (ctx == null) return;
                        long duration = System.currentTimeMillis() - start;
                        String output = "";
                        if (result != null && result.getOutput() != null) {
                            output = result.getOutput().toString();
                        }
                        collector.recordToolStep(ctx, finalToolName, finalInput,
                                TraceStep.truncate(output, 500), duration);
                        // 使用统计：截断前字符量（上下文成本代理指标）
                        collector.recordToolUsage(ctx, finalToolName, true, duration,
                                finalInput.length(), output.length());
                        if (finalJournal != null) {
                            finalJournal.toolCallFinished(param.getToolUseBlock(), result, duration);
                        }
                    })
                    .doOnError(error -> {
                        if (ctx == null) return;
                        collector.recordToolUsage(ctx, finalToolName, false,
                                System.currentTimeMillis() - start, finalInput.length(), 0);
                        if (finalJournal != null) {
                            finalJournal.toolCallFailed(param.getToolUseBlock(), error,
                                    System.currentTimeMillis() - start);
                        }
                    });
        });
    }

    // ==================== 辅助方法 ====================

    /** 这次调用的 Trace 上有没有事件日志；子 Agent 子树不入日志 */
    private static io.lumina.agent.journal.RunJournal journalOf(TraceContext ctx, reactor.util.context.ContextView ctxView) {
        if (ctx == null || Boolean.TRUE.equals(ctxView.getOrDefault(NESTED_AGENT, false))) {
            return null;
        }
        return ctx.getJournal();
    }

    /**
     * 从消息列表中提取最后一条用户消息的文本
     */
    private String extractUserInput(List<Msg> messages) {
        if (messages == null || messages.isEmpty()) return null;
        for (int i = messages.size() - 1; i >= 0; i--) {
            Msg msg = messages.get(i);
            if (msg.getRole() == io.agentscope.core.message.MsgRole.USER) {
                return msg.getTextContent();
            }
        }
        return messages.get(messages.size() - 1).getTextContent();
    }

    /**
     * 一次模型调用的流式累积：按 Agent 自己的方式把分片拼成完整的助手消息
     *
     * <p>累积失败（遇到没见过的分片形状）不影响推理链与执行，只是这一轮的模型输出不入事件日志。
     */
    private static final class ModelCallAccumulator {
        private final ReasoningContext reasoning;
        private ChatUsage usage;
        private String finishReason;
        private boolean broken;

        private ModelCallAccumulator(String agentName) {
            this.reasoning = new ReasoningContext(agentName != null ? agentName : "agent");
        }

        private void accept(ChatResponse response) {
            if (broken || response == null) return;
            try {
                reasoning.processChunk(response);
                if (response.getUsage() != null) {
                    usage = response.getUsage();
                }
                if (response.getFinishReason() != null) {
                    finishReason = response.getFinishReason();
                }
            } catch (RuntimeException e) {
                broken = true;
                log.debug("模型输出累积失败，这一轮的模型输出不入事件日志: {}", e.getMessage());
            }
        }

        private Msg finalMessage() {
            return broken ? null : reasoning.buildFinalMessage();
        }

        private ChatUsage usage() {
            return usage != null ? usage : reasoning.getChatUsage();
        }

        private String finishReason() {
            return finishReason;
        }
    }
}
