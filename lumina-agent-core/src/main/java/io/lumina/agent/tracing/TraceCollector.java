package io.lumina.agent.tracing;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.common.core.BaseContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;

/**
 * Trace 采集器——收集步骤 + 异步落库
 *
 * <p>使用 ThreadLocal 存储当前线程的 TraceContext（同步路径），
 * Reactor Context 用于异步路径（由 LuminaTraceTracer 注入）。
 *
 * <p>落库通过 {@link TraceSink} 异步执行，不阻塞主路径。
 *
 * @author Lumina Team
 * @since 3.7.0
 */
@Slf4j
@Component
public class TraceCollector {

    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TraceSink traceSink;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ToolUsageSink toolUsageSink;

    /** 成本账本出口（业务层注册）：与 Trace 落库同一条链上把步骤同步进账本；未注册时跳过 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CostSpanSink costSpanSink;

    /** 运行时审计事件出口（模型路由、检索证据）；未注册时跳过 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.audit.ExecutionAuditPort executionAuditPort;

    /** 会话事件日志出口（业务层注册）；未注册时不产生任何事件 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.journal.SessionEventSink sessionEventSink;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.config.LuminaAgentProperties agentProperties;

    /** 只读分类器：可证明只读的工具调用豁免写前日志 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.tool.security.ReadOnlyToolClassifier readOnlyClassifier;

    /**
     * 推理链开始执行即落库（执行中可见）
     *
     * <p>此前 Trace 行在执行结束时才落库：执行进行中（审批等待、长工具循环）推理链页看不到它，
     * 进程中途死亡时这一行永远不会写，事件轨迹面板也就没有入口。开启后开始时落一行"执行中"，
     * 执行中按步骤刷新，收尾时更新为终态；进程死亡的对账把残留的"执行中"改成 INTERRUPTED。
     */
    @org.springframework.beans.factory.annotation.Value("${lumina.agent.trace.live-progress:true}")
    private boolean liveProgress;

    /** 执行中进度刷新的最小间隔（毫秒） */
    @org.springframework.beans.factory.annotation.Value("${lumina.agent.trace.progress-flush-interval-ms:2000}")
    private long progressFlushIntervalMs;

    /** 收尾时状态还没定的说明（流被取消 / 连接断开 / 执行线程异常退出） */
    static final String INTERRUPTED_NOTE = "执行未正常结束（连接断开或被取消），结果未知";

    /** 审计 description 里证据列表的上限字符数 */
    static final int EVIDENCE_MAX_CHARS = 300;

    public TraceCollector(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** ThreadLocal 存储当前 TraceContext（同步执行路径） */
    private static final ThreadLocal<TraceContext> CURRENT = new ThreadLocal<>();

    /**
     * 开始一次 Trace
     */
    public TraceContext startTrace(String agentName) {
        TraceContext ctx = new TraceContext();
        ctx.setAgentName(agentName);
        // 租户与发起人在启动线程捕获（异步落库/工具使用记录线程无 ThreadLocal）
        ctx.setTenantId(BaseContext.getTenantId());
        ctx.setCreateBy(BaseContext.getUserId());

        // 这次执行同时是一个 Run：挂上事件日志（归属在首次落盘时取——那时引擎已填好 Agent / 会话 / 任务）
        io.lumina.agent.journal.RunJournal journal = newJournal(ctx);
        if (journal != null) {
            ctx.setJournal(journal);
        }

        CURRENT.set(ctx);
        // Trace UUID 走 BaseContext 跨线程传播：工具调用、审批记录、运行时审计据此关联到这次执行
        BaseContext.setTraceUuid(ctx.getTraceUuid());
        return ctx;
    }

    /**
     * 执行开始：落一行"执行中"
     *
     * <p>在 Agent / 会话 / 任务归属填进 ctx 之后调用。之后每记一步都会刷新进度（节流），收尾时更新为终态。
     */
    public void traceRunning(TraceContext ctx) {
        if (ctx == null || !liveProgress || traceSink == null || ctx.isTerminal()) return;
        ctx.markRowStarted();
        // 这一笔就是第一次刷新：之后的进度刷新从现在起节流
        ctx.setLastProgressFlushAt(System.currentTimeMillis());
        persist(ctx);
    }

    /**
     * 完成 Trace——异步落库
     */
    public void finishTrace(TraceContext ctx) {
        if (ctx == null) return;
        releaseThreadBinding(ctx);

        // 流被取消 / 连接断开时没有人标记终态：按中断闭合，不留一行永远"执行中"
        ctx.closeIfStillRunning(INTERRUPTED_NOTE);
        finishJournal(ctx);
        persist(ctx);
    }

    /**
     * 流式路径在装配完成时调用：从这一刻起这次 Trace 只走 Reactor Context（{@code contextWrite}），启动线程不再持有它。
     *
     * <p>不释放的话，线程池上的这个线程会一直带着一次已经结束的执行——之后落在它上面、又不在 Reactor Context 里的调用
     * （{@link io.lumina.agent.model.AgentRuntime#invoke} 这类从线程上读 Trace 的入口）会被记到那次执行名下。
     * 只解绑 Trace 本身：{@code BaseContext} 里的 traceUuid 留到收尾——调用方在同一个线程上阻塞订阅时，
     * 工具调用 / 审计记录还靠它关联到这次执行
     */
    public void detachFromThread(TraceContext ctx) {
        if (ctx != null && CURRENT.get() == ctx) {
            CURRENT.remove();
        }
    }

    /**
     * 只清属于这次 Trace 的线程绑定：收尾可能在别的线程上被调用（流式的收尾在 Reactor 的信号线程上），
     * 无条件清会动到那个线程上别的执行的绑定
     */
    private static void releaseThreadBinding(TraceContext ctx) {
        if (CURRENT.get() == ctx) {
            CURRENT.remove();
        }
        if (ctx.getTraceUuid() != null && ctx.getTraceUuid().equals(BaseContext.getTraceUuid())) {
            BaseContext.clearTraceUuid();
        }
    }

    // ==================== 会话事件日志 ====================

    /** 事件日志是否启用（业务层注册了出口且配置开启） */
    public boolean isJournalEnabled() {
        return sessionEventSink != null && agentProperties != null && agentProperties.getJournal().isEnabled();
    }

    /**
     * 事件日志的消息编解码（轨迹还原时读事件用；与写入时同一套序列化规则）
     */
    public io.lumina.agent.journal.JournalMsgCodec journalCodec() {
        return new io.lumina.agent.journal.JournalMsgCodec(objectMapper, journalMaxInlineChars());
    }

    /**
     * 这次工具调用是否豁免写前日志：可证明只读的工具没有副作用，事件日志写不进去也照常执行。
     * 判定不了的一律不豁免（fail-closed）
     */
    public boolean isJournalWalExempt(TraceContext ctx, String toolName, Map<String, Object> input) {
        if (readOnlyClassifier == null || toolName == null) return false;
        try {
            String paramsJson = input == null || input.isEmpty() ? null : objectMapper.writeValueAsString(input);
            io.lumina.agent.tool.security.ToolExecutionContext execution = new io.lumina.agent.tool.security.ToolExecutionContext(
                    toolName, null, paramsJson,
                    ctx != null ? ctx.getConversationUuid() : null,
                    ctx != null ? ctx.getTenantId() : null,
                    ctx != null ? ctx.getCreateBy() : null,
                    null,
                    ctx != null ? ctx.getAgentId() : null,
                    ctx != null ? ctx.getTraceUuid() : null);
            return readOnlyClassifier.isProvablyReadOnly(execution);
        } catch (Exception e) {
            return false;
        }
    }

    private io.lumina.agent.journal.RunJournal newJournal(TraceContext ctx) {
        if (!isJournalEnabled()) return null;
        io.lumina.agent.config.LuminaAgentProperties.JournalConfig config = agentProperties.getJournal();
        io.lumina.agent.journal.JournalSettings settings = new io.lumina.agent.journal.JournalSettings(
                config.getMaxInlineChars(), config.getMaxPayloadChars(), config.getMaxToolOutputChars(),
                config.getWalTimeoutMs(), config.getFinishTimeoutMs());
        return io.lumina.agent.journal.RunJournal.attach(sessionEventSink, journalCodec(),
                () -> journalOriginOf(ctx), settings);
    }

    /** Run 的归属：Turn = 异步任务的任务 UUID，交互式执行用自己的 Trace UUID；Run = 这次执行（续跑带来源） */
    private static io.lumina.agent.journal.RunJournal.Origin journalOriginOf(TraceContext ctx) {
        String turnId = ctx.getTaskUuid() != null ? ctx.getTaskUuid() : ctx.getTraceUuid();
        io.lumina.agent.journal.ResumeContext resume = ctx.getResume();
        return new io.lumina.agent.journal.RunJournal.Origin(new io.lumina.agent.journal.SessionRunInfo(
                turnId, ctx.getTraceUuid(), 0, ctx.getTenantId(), ctx.getCreateBy(), ctx.getAgentId(),
                ctx.getAgentName(), ctx.getAgentType(), ctx.getConversationUuid(), ctx.getTaskUuid(),
                resume != null ? resume.resumedFromRunId() : null, resume != null ? resume.resumedBy() : null),
                ctx.getInputText());
    }

    private void finishJournal(TraceContext ctx) {
        io.lumina.agent.journal.RunJournal journal = ctx.getJournal();
        if (journal == null) return;
        try {
            journal.finish(ctx.getStatus(), ctx.getOutputText());
        } catch (RuntimeException e) {
            log.warn("事件日志收尾失败（不影响主流程）: traceUuid={}, error={}", ctx.getTraceUuid(), e.getMessage());
        }
    }

    private int journalMaxInlineChars() {
        return agentProperties != null && agentProperties.getJournal().getMaxInlineChars() > 0
                ? agentProperties.getJournal().getMaxInlineChars() : 200_000;
    }

    /**
     * 持久化一次独立的 Trace（不读写调用线程的 ThreadLocal）
     *
     * <p>内部 LLM 调用（上下文摘要 / 反思记忆 / 记忆整理 / 复杂度路由 / LLM 评分）不属于任何 Agent 执行链路，
     * 不能借用 {@link #startTrace}/{@link #finishTrace}：它们操作 ThreadLocal，会覆盖或清掉调用线程上
     * 正在进行的执行 Trace。归属（租户 / Agent / 会话 / 发起人）由调用方在启动线程填进 ctx。
     *
     * @param ctx 已填好归属、步骤与终态的 Trace 上下文
     */
    public void saveStandalone(TraceContext ctx) {
        if (ctx == null) return;
        ctx.closeIfStillRunning(INTERRUPTED_NOTE);
        persist(ctx);
    }

    /** 执行中的那一行现在能不能刷新：开始执行时落过库、功能开着、还没有终态 */
    private boolean isLiveRow(TraceContext ctx) {
        return ctx != null && liveProgress && traceSink != null && ctx.isRowStarted() && !ctx.isTerminal();
    }

    /** 执行中的进度刷新（节流：同一次 Trace 至多每 {@code progress-flush-interval-ms} 一次；收尾不节流） */
    private void flushProgress(TraceContext ctx) {
        if (!isLiveRow(ctx)) return;
        long now = System.currentTimeMillis();
        if (now - ctx.getLastProgressFlushAt() < progressFlushIntervalMs) return;
        ctx.setLastProgressFlushAt(now);
        persist(ctx);
    }

    /**
     * 立即刷新执行中的那一行（不经节流）
     *
     * <p>用在"接下来可能要等很久"的时刻：工具调用开始（等审批时执行就停在这里）。
     * 这时前面的推理步骤要已经落库——否则页面上一直显示"等待第一步"。
     */
    public void flushProgressNow(TraceContext ctx) {
        if (!isLiveRow(ctx)) return;
        ctx.setLastProgressFlushAt(System.currentTimeMillis());
        persist(ctx);
    }

    /**
     * 落库：同一次 Trace 的多次落库（执行中的刷新与收尾）串成一条链按序执行
     *
     * <p>每次落库读的都是 ctx 的当前状态，所以链上任何一次写下的都是写下那一刻的最新值。
     */
    private void persist(TraceContext ctx) {
        // traceSink 可能为 null（如 base 模块测试无 AgentTraceSink）；两个出口都没有才跳过
        if (traceSink == null && costSpanSink == null) return;

        CompletableFuture<Void> done = new CompletableFuture<>();
        CompletableFuture<Void> previous = ctx.queuePersist(done);
        if (previous == null) {
            CompletableFuture.runAsync(() -> write(ctx, done));
        } else {
            // 上一笔写完再排这一笔。上一笔可能早已完成（回调会在调用线程上直接执行）：
            // 这里仍然交给线程池，不在执行线程 / Reactor 线程上碰数据库
            previous.whenComplete((ignored, error) -> CompletableFuture.runAsync(() -> write(ctx, done)));
        }
    }

    private void write(TraceContext ctx, CompletableFuture<Void> done) {
        try {
            // Trace 行先落，账本后同步：两个出口各自容错，一个失败不拖累另一个
            if (traceSink != null) {
                try {
                    traceSink.save(ctx);
                } catch (Exception e) {
                    log.warn("Trace 落库失败（不影响主流程）: traceUuid={}, error={}",
                            ctx.getTraceUuid(), e.getMessage());
                }
            }
            if (costSpanSink != null) {
                try {
                    costSpanSink.sync(ctx);
                } catch (Exception e) {
                    log.warn("成本账本同步失败（不影响主流程，下次同步补齐）: traceUuid={}, error={}",
                            ctx.getTraceUuid(), e.getMessage());
                }
            }
        } finally {
            done.complete(null);
        }
    }

    /**
     * 开始记录推理步骤（在 LLM 调用前调用，记录开始时间）
     *
     * @param ctx Trace 上下文
     * @return 创建的 TraceStep（尚未 finish，供后续 finishReasoningStep 使用）
     */
    public TraceStep startReasoningStep(TraceContext ctx) {
        if (ctx == null) return null;
        return ctx.newStep("REASONING", "LLM 推理");
    }

    /**
     * 完成推理步骤（在 LLM 返回 usage 后调用，计算实际耗时）
     *
     * @param ctx              Trace 上下文
     * @param step             startReasoningStep 返回的 step
     * @param promptTokens     输入 Token 数
     * @param completionTokens 输出 Token 数
     */
    public void finishReasoningStep(TraceContext ctx, TraceStep step, int promptTokens, int completionTokens) {
        if (ctx == null || step == null) return;
        step.setPromptTokens(promptTokens);
        step.setCompletionTokens(completionTokens);
        step.finish();
        ctx.addStep(step);
        flushProgress(ctx);
    }

    /**
     * 记录推理步骤（一次性完成，无耗时测量——兼容旧调用方）
     *
     * @param ctx              Trace 上下文
     * @param promptTokens     输入 Token 数
     * @param completionTokens 输出 Token 数
     */
    public void recordReasoningStep(TraceContext ctx, int promptTokens, int completionTokens) {
        if (ctx == null) return;
        TraceStep step = ctx.newStep("REASONING", "LLM 推理");
        step.setPromptTokens(promptTokens);
        step.setCompletionTokens(completionTokens);
        step.finish();
        ctx.addStep(step);
        flushProgress(ctx);
    }

    /**
     * 记录工具调用步骤
     *
     * @param ctx        Trace 上下文（从 Reactor Context 取得）
     */
    public void recordToolStep(TraceContext ctx, String toolName, String input, String output, long durationMs) {
        recordToolStep(ctx, null, null, toolName, input, output, durationMs, null, null, null);
    }

    /**
     * 记录工具调用步骤（带归因与未截断的字符数）
     *
     * @param ctx         Trace 上下文
     * @param actorType   发起调用的执行者类型（{@link TraceStep#ACTOR_MAIN} 等）；归因不到传 null
     * @param actor       发起这次调用的 Agent（主 Agent / 子 Agent 名）；归因不到传 null
     * @param input       入参（截断后的文本）
     * @param output      结果或错误摘要（截断后的文本）
     * @param inputChars  入参完整字符数（截断前；拿不到传 null）
     * @param outputChars 结果完整字符数（截断前；拿不到传 null）
     * @param success     是否成功；null 表示不适用
     */
    public void recordToolStep(TraceContext ctx, String actorType, String actor, String toolName, String input,
                               String output, long durationMs, Integer inputChars, Integer outputChars,
                               Boolean success) {
        if (ctx == null) return;

        TraceStep step = ctx.newStep("TOOL_CALL", "工具: " + toolName);
        step.setInput(input);
        step.setOutput(output);
        step.setDurationMs(durationMs);
        step.setToolName(toolName);
        step.setActorType(actorType);
        step.setActor(actor);
        step.setInputChars(inputChars);
        step.setOutputChars(outputChars);
        step.setSuccess(success);
        ctx.addStep(step);
        flushProgress(ctx);
    }

    /**
     * 记录一次工具使用（聚合统计事实，成功/失败均记）——异步落库
     *
     * <p>与 {@link #recordToolStep} 分工：trace 步骤存截断明细供调试，
     * 本方法存最小事实（成败/耗时/字符量）供工具使用分析。sink 未注册时跳过。
     *
     * @since 3.12.0
     */
    public void recordToolUsage(TraceContext ctx, String toolName, boolean success,
                                long durationMs, int inputChars, int resultChars) {
        if (ctx == null || toolUsageSink == null) return;

        ToolUsageRecord record = new ToolUsageRecord(ctx.getAgentId(), ctx.getAgentName(),
                ctx.getTenantId(), toolName, success, durationMs, inputChars, resultChars,
                System.currentTimeMillis(), ctx.getTraceUuid(), ctx.getConversationUuid());
        CompletableFuture.runAsync(() -> {
            try {
                toolUsageSink.record(record);
            } catch (Exception e) {
                log.warn("工具使用记录落库失败（不影响主流程）: tool={}, agent={}, error={}",
                        toolName, ctx.getAgentName(), e.getMessage());
            }
        });
    }

    /**
     * 记录 RAG 检索步骤（手动埋点，从 ThreadLocal 取 ctx）
     */
    public void recordRetrievalStep(String query, int retrievedCount, double topScore, String preview) {
        TraceContext ctx = getCurrentContext();
        if (ctx == null) return;

        TraceStep step = ctx.newStep("RETRIEVAL", "RAG 检索");
        step.setInput(TraceStep.truncate(query, 500));
        step.setOutput(String.format("召回 %d 个片段，最高分 %.2f", retrievedCount, topScore));
        step.finish();
        ctx.addStep(step);
    }

    /**
     * 记录 RAG 检索步骤（显式传入 ctx，用于 Reactor Context 路径）
     */
    public void recordRetrievalStep(TraceContext ctx, String query, int retrievedCount, double topScore, String preview) {
        if (ctx == null) return;

        TraceStep step = ctx.newStep("RETRIEVAL", "RAG 检索");
        step.setInput(TraceStep.truncate(query, 500));
        step.setOutput(String.format("召回 %d 个片段，最高分 %.2f", retrievedCount, topScore));
        step.finish();
        ctx.addStep(step);
    }

    /**
     * 记录一次 RAG 检索：Trace 步骤 + 审计事件（检索证据）
     *
     * <p>"检索了什么、命中了哪些文档"是采购方要求能从审计面回答的四类 AI 事件之一。
     * 审计里只放证据清单（文档 ID、命中数、最高分），不放检索原文与片段内容——原文在会话消息里，
     * 片段内容属于知识库数据，不随审计日志外发。
     *
     * @param ctx            Trace 上下文
     * @param query          检索 query（只进 Trace 步骤，截断 500 字符）
     * @param docIds         命中文档 ID（按得分倒序）
     * @param retrievedCount 命中片段数
     * @param topScore       最高得分
     */
    public void recordRetrievalEvidence(TraceContext ctx, String query, List<String> docIds,
                                        int retrievedCount, double topScore) {
        // Trace 步骤要有 ctx（线程切换后 ThreadLocal 可能取不到）；审计事件的归属拿不到 ctx 时回退 BaseContext
        // （已接入 Micrometer 上下文传播，含 traceUuid），检索证据不因为线程切换而漏记
        if (ctx != null) {
            recordRetrievalStep(ctx, query, retrievedCount, topScore, null);
        }

        if (executionAuditPort == null) {
            return;
        }
        String evidence = docIds == null ? "" : String.join(", ", docIds);
        if (evidence.length() > EVIDENCE_MAX_CHARS) {
            evidence = evidence.substring(0, EVIDENCE_MAX_CHARS - 1) + "…";
        }
        publishAudit(new io.lumina.agent.audit.ExecutionAuditEvent(
                "retrieval", "EXECUTE",
                String.format("知识库检索：召回 %d 个片段，最高分 %.2f；证据：%s", retrievedCount, topScore,
                        evidence.isEmpty() ? "-" : evidence),
                "Retrieval", ctx != null ? ctx.getConversationUuid() : BaseContext.getConversationId(),
                ctx != null ? ctx.getTenantId() : BaseContext.getTenantId(),
                ctx != null ? ctx.getCreateBy() : BaseContext.getUserId(),
                ctx != null ? ctx.getAgentId() : BaseContext.getAgentId(),
                ctx != null ? ctx.getTraceUuid() : BaseContext.getTraceUuid(),
                ctx != null ? ctx.getConversationUuid() : BaseContext.getConversationId(),
                io.lumina.agent.audit.ExecutionAuditEvent.METHOD_ENGINE));
    }

    /**
     * 记录一次 RAG 检索（从 ThreadLocal 取 ctx，同步执行路径）
     */
    public void recordRetrievalEvidence(String query, List<String> docIds, int retrievedCount, double topScore) {
        recordRetrievalEvidence(getCurrentContext(), query, docIds, retrievedCount, topScore);
    }

    /**
     * 记录一次模型路由决策（审计事件 model_route）
     *
     * @param ctx             Trace 上下文
     * @param requestedModel  路由前的模型
     * @param routedModel     路由后的模型；null 表示按默认模型
     */
    public void auditModelRoute(TraceContext ctx, String requestedModel, String routedModel) {
        if (ctx == null || executionAuditPort == null) {
            return;
        }
        String from = requestedModel != null ? requestedModel : "-";
        publishAudit(new io.lumina.agent.audit.ExecutionAuditEvent(
                "model_route", "EXECUTE",
                routedModel != null ? "模型路由：" + from + " → " + routedModel : "模型路由：按默认模型 " + from,
                "ModelRoute", routedModel != null ? routedModel : from, ctx.getTenantId(), ctx.getCreateBy(),
                ctx.getAgentId(), ctx.getTraceUuid(), ctx.getConversationUuid(),
                io.lumina.agent.audit.ExecutionAuditEvent.METHOD_ENGINE));
    }

    /** 审计失败只记日志，不影响执行 */
    private void publishAudit(io.lumina.agent.audit.ExecutionAuditEvent event) {
        try {
            executionAuditPort.publish(event);
        } catch (Exception e) {
            log.warn("运行时审计事件发布失败（不影响主流程）: module={}, action={}, error={}",
                    event.module(), event.action(), e.getMessage());
        }
    }

    /**
     * 记录汇总步骤（PlanAndExecute 的 Summarizer 阶段）
     *
     * @param ctx        Trace 上下文（从 ThreadLocal 取）
     * @param input      汇总输入（各子任务结果拼接）
     * @param output     汇总输出（最终回复）
     * @param durationMs 耗时
     */
    public void recordSummarizeStep(TraceContext ctx, String input, String output, long durationMs) {
        if (ctx == null) return;

        TraceStep step = ctx.newStep("SUMMARIZE", "结果汇总");
        step.setInput(TraceStep.truncate(input, 500));
        step.setOutput(TraceStep.truncate(output, 500));
        step.setDurationMs(durationMs);
        step.finish();
        ctx.addStep(step);
    }

    /**
     * 记录记忆注入步骤（手动埋点，从 ThreadLocal 取 ctx）
     */
    public void recordMemoryStep(int longTermCount, int shortTermCount) {
        TraceContext ctx = getCurrentContext();
        if (ctx == null) return;

        TraceStep step = ctx.newStep("MEMORY_INJECTION", "上下文构建");
        step.setOutput(String.format("长期记忆 %d 条 + 短期记忆 %d 条", longTermCount, shortTermCount));
        step.finish();
        ctx.addStep(step);
    }

    /**
     * 记录记忆注入步骤（显式传入 ctx，用于 Reactor Context 路径）
     */
    public void recordMemoryStep(TraceContext ctx, int longTermCount, int shortTermCount) {
        if (ctx == null) return;

        TraceStep step = ctx.newStep("MEMORY_INJECTION", "上下文构建");
        step.setOutput(String.format("长期记忆 %d 条 + 短期记忆 %d 条", longTermCount, shortTermCount));
        step.finish();
        ctx.addStep(step);
    }

    /**
     * 获取当前 TraceContext（ThreadLocal）
     */
    public TraceContext getCurrentContext() {
        return CURRENT.get();
    }

    /**
     * 设置当前 TraceContext（供 DefaultAgentExecutionEngine 同步路径使用）
     */
    public void setCurrentContext(TraceContext ctx) {
        CURRENT.set(ctx);
    }

    /**
     * 清理当前 TraceContext
     */
    public void clearCurrentContext() {
        CURRENT.remove();
    }

    /**
     * 在这段同步代码执行期间，让当前线程的 Trace 指向 {@code ctx}（结束后还原成原来的值）
     *
     * <p>编排器（多 Agent 的主管、规划器）用 {@code agent.call().block()} 另起一条 Reactor 链，Reactor Context 传不过去，
     * Tracer 靠线程上的 Trace 兜底。同步路径的 {@link #startTrace} 就在执行线程上，天然可见；流式路径里同步执行的段落
     * 落在工作线程上，要由调用方用这个方法把 Trace 带过去——否则编排里的模型调用一条都记不到：推理链没有步骤、
     * 成本账本没有行、预算也不计。
     *
     * @param ctx    这次执行的 Trace；为空时原样执行
     * @param action 要执行的同步代码
     */
    public static <T> T withCurrentContext(TraceContext ctx, java.util.function.Supplier<T> action) {
        if (ctx == null) {
            return action.get();
        }
        TraceContext previous = CURRENT.get();
        CURRENT.set(ctx);
        try {
            return action.get();
        } finally {
            if (previous != null) {
                CURRENT.set(previous);
            } else {
                CURRENT.remove();
            }
        }
    }
}
