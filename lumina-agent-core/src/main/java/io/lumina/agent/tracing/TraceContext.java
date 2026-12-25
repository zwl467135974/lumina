package io.lumina.agent.tracing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 单次 Agent 执行的 Trace 上下文
 *
 * <p>贯穿整个执行链路，收集所有步骤，最终由 TraceCollector 异步落库。
 *
 * @author Lumina Team
 * @since 3.7.0
 */
public class TraceContext {

    /** Reactor Context 中存储 TraceContext 的 key */
    public static final String KEY = "lumina.trace.context";

    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";
    /** 执行没有走到正常结束（连接断开 / 被取消 / 进程死亡）：结果未知 */
    public static final String STATUS_INTERRUPTED = "INTERRUPTED";

    /** agent_type 标记：这一条 Trace 是内部 LLM 调用（上下文摘要 / 复杂度路由 / LLM 评分…），不是 Agent 执行 */
    public static final String AGENT_TYPE_INTERNAL_LLM = "INTERNAL_LLM";

    private final String traceUuid;
    private String agentName;
    private String agentType;
    private Long agentId;
    private Long tenantId;
    /** 发起人（在启动线程捕获：异步落库线程上没有 BaseContext） */
    private Long createBy;
    private String conversationUuid;
    private String taskUuid;

    private String inputText;
    private String outputText;
    /** 落库线程会读：收尾前的进度刷新与收尾本身都可能在不同线程上写它 */
    private volatile String status = STATUS_RUNNING;

    private volatile int totalPromptTokens;
    private volatile int totalCompletionTokens;

    private final long startedAt;
    private long finishedAt;
    private long durationMs;

    private final List<TraceStep> steps = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger seqCounter = new AtomicInteger(0);

    /** 会话事件日志（这次执行 = 一个 Run）；未启用事件日志时为 null */
    private volatile io.lumina.agent.journal.RunJournal journal;

    /** 续跑上下文（这次执行是从一次中断的 Run 续跑的）；非续跑为 null */
    private volatile io.lumina.agent.journal.ResumeContext resume;

    /** 执行中的那一行已经落库：之后才按步骤刷新进度 */
    private volatile boolean rowStarted;
    private volatile long lastProgressFlushAt;

    /** 同一次 Trace 的落库串成一条链（执行中的进度刷新与收尾可能同时到达） */
    private final AtomicReference<CompletableFuture<Void>> persistTail = new AtomicReference<>();

    public TraceContext() {
        this.traceUuid = UUID.randomUUID().toString();
        this.startedAt = System.currentTimeMillis();
    }

    /**
     * 创建新步骤并自动编号
     */
    public TraceStep newStep(String type, String name) {
        return TraceStep.start(seqCounter.incrementAndGet(), type, name);
    }

    /**
     * 添加已完成步骤
     */
    public void addStep(TraceStep step) {
        if (step != null) {
            steps.add(step);
            if (step.getPromptTokens() != null) {
                totalPromptTokens += step.getPromptTokens();
            }
            if (step.getCompletionTokens() != null) {
                totalCompletionTokens += step.getCompletionTokens();
            }
        }
    }

    /**
     * 标记执行成功
     */
    public void markSuccess(String output) {
        this.outputText = TraceStep.truncate(output, 2000);
        this.status = STATUS_SUCCESS;
        this.finishedAt = System.currentTimeMillis();
        this.durationMs = finishedAt - startedAt;
    }

    /**
     * 标记执行失败
     */
    public void markFailed(String error) {
        this.outputText = TraceStep.truncate(error, 2000);
        this.status = STATUS_FAILED;
        this.finishedAt = System.currentTimeMillis();
        this.durationMs = finishedAt - startedAt;
    }

    /**
     * 标记执行中断（结果未知）：流被取消 / 连接断开 / 进程死亡
     *
     * <p>已有终态时不覆盖。
     */
    public void markInterrupted(String note) {
        if (isTerminal()) {
            return;
        }
        this.outputText = TraceStep.truncate(note, 2000);
        this.status = STATUS_INTERRUPTED;
        this.finishedAt = System.currentTimeMillis();
        this.durationMs = finishedAt - startedAt;
    }

    /** 已有终态（成功 / 失败 / 中断） */
    public boolean isTerminal() {
        return !STATUS_RUNNING.equals(status);
    }

    /**
     * 收尾时状态还没定就按中断闭合
     *
     * <p>流式执行被取消（客户端断开）时没有人标记成功或失败；不闭合的话那一行会永远是"执行中"。
     */
    public void closeIfStillRunning(String note) {
        if (!isTerminal()) {
            markInterrupted(note);
        }
    }

    /** 步骤快照（执行线程还在往后追加时，落库线程读的必须是这份拷贝） */
    public List<TraceStep> snapshotSteps() {
        synchronized (steps) {
            return new ArrayList<>(steps);
        }
    }

    /**
     * 把一次落库排到这次 Trace 的落库链尾
     *
     * @return 上一次落库的完成标记；{@code null} 表示前面没有在途的落库，可以直接执行
     */
    public CompletableFuture<Void> queuePersist(CompletableFuture<Void> marker) {
        return persistTail.getAndSet(marker);
    }

    public boolean isRowStarted() { return rowStarted; }
    public void markRowStarted() { this.rowStarted = true; }
    public long getLastProgressFlushAt() { return lastProgressFlushAt; }
    public void setLastProgressFlushAt(long at) { this.lastProgressFlushAt = at; }

    // === getter ===

    public String getTraceUuid() { return traceUuid; }
    public String getAgentName() { return agentName; }
    public void setAgentName(String agentName) { this.agentName = agentName; }
    public String getAgentType() { return agentType; }
    public void setAgentType(String agentType) { this.agentType = agentType; }
    public Long getAgentId() { return agentId; }
    public void setAgentId(Long agentId) { this.agentId = agentId; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public Long getCreateBy() { return createBy; }
    public void setCreateBy(Long createBy) { this.createBy = createBy; }
    public String getConversationUuid() { return conversationUuid; }
    public void setConversationUuid(String conversationUuid) { this.conversationUuid = conversationUuid; }
    public String getTaskUuid() { return taskUuid; }
    public void setTaskUuid(String taskUuid) { this.taskUuid = taskUuid; }
    public String getInputText() { return inputText; }
    public void setInputText(String inputText) { this.inputText = TraceStep.truncate(inputText, 2000); }
    public String getOutputText() { return outputText; }
    public String getStatus() { return status; }
    public int getTotalPromptTokens() { return totalPromptTokens; }
    public int getTotalCompletionTokens() { return totalCompletionTokens; }
    public int getTotalTokens() { return totalPromptTokens + totalCompletionTokens; }
    public long getStartedAt() { return startedAt; }
    public long getFinishedAt() { return finishedAt; }
    public long getDurationMs() { return durationMs; }

    public io.lumina.agent.journal.RunJournal getJournal() { return journal; }
    public void setJournal(io.lumina.agent.journal.RunJournal journal) { this.journal = journal; }
    public io.lumina.agent.journal.ResumeContext getResume() { return resume; }
    public void setResume(io.lumina.agent.journal.ResumeContext resume) { this.resume = resume; }
    public List<TraceStep> getSteps() { return steps; }
}
