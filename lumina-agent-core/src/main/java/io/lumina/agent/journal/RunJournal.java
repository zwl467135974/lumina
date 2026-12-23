package io.lumina.agent.journal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.ToolSchema;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * 一次 Run 的事件日志写入器（每个 TraceContext 一个）
 *
 * <p>把 AgentScope Tracer 边界上的事实翻译成有序事件：{@code RUN_STARTED →
 * [MODEL_INPUT → MODEL_CALL_FINISHED → (TOOL_CALL_STARTED → TOOL_CALL_FINISHED|FAILED)+ → CHECKPOINT]* → RUN_FINISHED}。
 *
 * <p>两类写入，两种失败语义：
 * <ul>
 *   <li><b>写前日志</b>（{@link #toolCallStarted}）：工具调用意图先于执行落盘。落不了盘就不执行这次调用
 *       （{@link WriteAheadFailed}）——进程崩溃后才能回答"哪些调用可能已经执行"。可证明只读的工具没有副作用，
 *       豁免这一条：照常执行，只是轨迹标记为不完整</li>
 *   <li><b>其余事件</b>：尽力而为。写失败只记日志、把 Run 标成不完整（不能用于续跑），不打断执行</li>
 * </ul>
 *
 * <p>写入排队在一条串行的 future 链上（保持 seq 顺序；模型流的回调线程上不做阻塞落库），
 * 需要落盘保证的事件在链上等待。
 *
 * <p>Run 内第一个进入的 Agent 是主 Agent；子 Agent（多 Agent、PlanAndExecute 的规划 / 执行器）的调用不入日志——
 * 增量编码假设的是单条线性的模型输入序列。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
public final class RunJournal {

    /** 写前日志没能落盘：这次工具调用不得执行 */
    public static final class WriteAheadFailed extends RuntimeException {
        public WriteAheadFailed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** 事件被降级存储时载荷里的标记键 */
    static final String TRUNCATED_FIELD = "truncated";

    /** Run 的归属与输入（首次落盘时取：此刻引擎已经把 Agent / 会话 / 任务填进 Trace 上下文） */
    public record Origin(SessionRunInfo info, String inputText) {
    }

    private final SessionEventSink sink;
    private final JournalMsgCodec codec;
    private final ObjectMapper mapper;
    private final Supplier<Origin> origin;
    private final JournalSettings settings;
    private final Object lock = new Object();

    private SessionRunInfo pendingInfo;
    private volatile SessionRunInfo openedInfo;
    private String mainAgentName;
    private int seq;
    private int modelCalls;
    private int toolCalls;
    /** 已开始、尚未结束的工具调用（toolCallId → 工具名），非空即不在安全边界上 */
    private final Map<String, String> unfinishedTools = new LinkedHashMap<>();
    private List<String> previousHashes = List.of();
    private String previousToolsHash;
    private String lastAssistantMessageId;
    private boolean finished;
    private boolean incomplete;
    private final AtomicBoolean writeFailed = new AtomicBoolean();
    private CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);

    RunJournal(SessionEventSink sink, JournalMsgCodec codec, ObjectMapper mapper,
               Supplier<Origin> origin, JournalSettings settings) {
        this.sink = sink;
        this.codec = codec;
        this.mapper = mapper;
        this.origin = origin;
        this.settings = settings;
    }

    /**
     * 把事件日志挂到一次执行上
     *
     * @param sink     落盘出口
     * @param codec    消息编解码（与 sink 共用同一个 ObjectMapper）
     * @param origin   Run 的归属（延迟到首次落盘时取）
     * @param settings 运行参数
     */
    public static RunJournal attach(SessionEventSink sink, JournalMsgCodec codec,
                                    Supplier<Origin> origin, JournalSettings settings) {
        return new RunJournal(sink, codec, codec.mapper(), origin, settings);
    }

    /**
     * 一个 Agent 进入执行：首次进入即写 RUN_STARTED
     *
     * @return true = 这是主 Agent，它的模型 / 工具调用要入日志；false = 子 Agent
     */
    public boolean agentEntered(String agentName) {
        synchronized (lock) {
            if (finished) {
                return false;
            }
            ensureOpen();
            if (mainAgentName == null) {
                mainAgentName = agentName;
            }
            return Objects.equals(mainAgentName, agentName);
        }
    }

    /**
     * 一次模型调用的可见输入（相对上一次调用的增量）。上一次调用之后没有未完成的工具调用时，先写一条 CHECKPOINT
     */
    public void modelInput(List<Msg> inputs, List<ToolSchema> tools) {
        CompletableFuture<Void> step;
        synchronized (lock) {
            if (!ensureOpen()) {
                return;
            }
            if (modelCalls > 0 && unfinishedTools.isEmpty()) {
                ObjectNode checkpoint = mapper.createObjectNode();
                checkpoint.put("afterSeq", seq);
                checkpoint.put("modelCalls", modelCalls);
                checkpoint.put("toolCalls", toolCalls);
                enqueue(SessionEventType.CHECKPOINT, null, null, false, checkpoint);
            }
            modelCalls++;

            ArrayNode encoded = codec.toJson(inputs == null ? List.of() : inputs);
            List<String> hashes = new ArrayList<>(encoded.size());
            for (JsonNode node : encoded) {
                hashes.add(codec.hash((ObjectNode) node));
            }
            int keep = modelCalls == 1 ? 0 : commonPrefix(previousHashes, hashes);

            ObjectNode payload = mapper.createObjectNode();
            payload.put("call", modelCalls);
            payload.put("count", encoded.size());
            payload.put("keep", keep);
            ArrayNode messages = payload.putArray("messages");
            for (int i = keep; i < encoded.size(); i++) {
                messages.add(encoded.get(i));
            }
            ObjectNode toolsNode = toolsPayload(tools);
            if (toolsNode != null) {
                payload.set("tools", toolsNode);
            }
            step = enqueue(SessionEventType.MODEL_INPUT, null, null, true, payload);
            previousHashes = hashes;
        }
        // 模型调用没有副作用，这条写不进去不必拦执行——但丢失了输入的轨迹不能用于续跑
        awaitQuietly(step, "MODEL_INPUT");
    }

    /**
     * 一次模型调用结束：模型给出的完整助手消息（流式分片已累积）、token 用量、结束原因、耗时
     */
    public void modelCallFinished(Msg assistantMessage, ChatUsage usage, String finishReason, long durationMs) {
        synchronized (lock) {
            if (finished || pendingInfo == null) {
                return;
            }
            ObjectNode payload = mapper.createObjectNode();
            payload.put("call", modelCalls);
            payload.put("finishReason", finishReason);
            payload.put("durationMs", durationMs);
            if (usage != null) {
                ObjectNode usageNode = payload.putObject("usage");
                usageNode.put("input", usage.getInputTokens());
                usageNode.put("output", usage.getOutputTokens());
                usageNode.put("cached", usage.getCachedTokens());
                usageNode.put("total", usage.getTotalTokens());
            }
            String messageId = assistantMessage != null ? assistantMessage.getId() : null;
            if (assistantMessage != null) {
                payload.set("message", codec.toJson(assistantMessage));
            }
            lastAssistantMessageId = messageId;
            enqueue(SessionEventType.MODEL_CALL_FINISHED, messageId, null, true, payload);
        }
    }

    /**
     * 工具调用意图——写前日志：返回即已落盘
     *
     * @param walExempt true = 可证明只读的工具：写前日志失败也照常执行（没有副作用可丢），轨迹标记不完整
     * @throws WriteAheadFailed 意图没能落盘（且不豁免）：调用方不得执行这次工具调用
     */
    public void toolCallStarted(ToolUseBlock toolUse, boolean walExempt) {
        String toolCallId = toolUse != null ? toolUse.getId() : null;
        String toolName = toolUse != null ? toolUse.getName() : "unknown";
        CompletableFuture<Void> step;
        boolean refused;
        synchronized (lock) {
            if (finished) {
                return;
            }
            refused = writeFailed.get() || !ensureOpen();
            if (refused) {
                step = null;
            } else {
                toolCalls++;
                unfinishedTools.put(toolCallId, toolName);
                ObjectNode payload = mapper.createObjectNode();
                payload.put("toolName", toolName);
                if (toolUse.getInput() != null) {
                    payload.set("input", trimmed(mapper.valueToTree(toolUse.getInput())));
                }
                step = enqueue(SessionEventType.TOOL_CALL_STARTED, lastAssistantMessageId, toolCallId, true, payload);
            }
        }
        if (!refused) {
            WriteAheadFailed failure = null;
            try {
                await(step, settings.walTimeoutMs(), SessionEventType.TOOL_CALL_STARTED);
                return;
            } catch (WriteAheadFailed e) {
                refused = true;
                failure = e;
                log.warn("工具调用意图写入事件日志失败: tool={}, error={}", toolName, e.getMessage());
            }
            retract(toolCallId);
            if (!walExempt) {
                throw new WriteAheadFailed("事件日志不可写，工具调用未执行: " + toolName
                        + "（" + failure.getMessage() + "）", failure);
            }
        } else if (!walExempt) {
            throw new WriteAheadFailed("事件日志不可写，工具调用未执行: " + toolName
                    + "（日志此前已有写入失败）", null);
        }
        // 可证明只读的工具没有副作用可丢：照常执行
        synchronized (lock) {
            incomplete = true;
        }
        log.warn("事件日志不可写，只读工具照常执行（本次 Run 的轨迹不完整，不能用于续跑）: tool={}", toolName);
    }

    /** 工具调用成功结束（结果块的状态可能是 SUCCESS / ERROR / DENIED…，以结果块为准） */
    public void toolCallFinished(ToolUseBlock toolUse, ToolResultBlock result, long durationMs) {
        String toolCallId = toolUse != null ? toolUse.getId() : null;
        String toolName = toolUse != null ? toolUse.getName() : "unknown";
        synchronized (lock) {
            if (finished || !unfinishedTools.containsKey(toolCallId)) {
                return;
            }
            unfinishedTools.remove(toolCallId);
            ObjectNode payload = mapper.createObjectNode();
            payload.put("toolName", toolName);
            payload.put("state", result != null && result.getState() != null ? String.valueOf(result.getState()) : "SUCCESS");
            payload.put("durationMs", durationMs);
            payload.put("resultText", truncate(resultTextOf(result), settings.maxToolOutputChars()));
            if (result != null && result.getOutput() != null) {
                payload.set("output", trimmed(mapper.valueToTree(result.getOutput())));
            }
            enqueue(SessionEventType.TOOL_CALL_FINISHED, null, toolCallId, true, payload);
        }
    }

    /**
     * 续跑守卫拒绝了一次结果未知的工具调用：这次没有执行，模型收到拒绝结果
     *
     * <p>不写写前日志（没有副作用可丢，写前日志的"意图先落盘才执行"针对的是真要执行的调用）。
     * 记成 {@code TOOL_CALL_FINISHED}、state=DENIED、executed=false——投影把它还原成模型看到的那条拒绝结果，
     * 续跑名单（{@link JournalResume}）也不会把它当成"结果已知"。
     *
     * @param reason 拒绝原因（如 {@code resume_guard}）
     */
    public void toolCallRefused(ToolUseBlock toolUse, String reason, String resultText) {
        String toolCallId = toolUse != null ? toolUse.getId() : null;
        String toolName = toolUse != null ? toolUse.getName() : "unknown";
        synchronized (lock) {
            if (finished || pendingInfo == null || writeFailed.get()) {
                return;
            }
            ObjectNode payload = mapper.createObjectNode();
            payload.put("toolName", toolName);
            payload.put("state", "DENIED");
            payload.put("durationMs", 0L);
            payload.put("resultText", truncate(resultText, settings.maxToolOutputChars()));
            payload.put("executed", false);
            payload.put("reason", reason);
            enqueue(SessionEventType.TOOL_CALL_FINISHED, lastAssistantMessageId, toolCallId, true, payload);
        }
    }

    /** 工具调用以异常结束 */
    public void toolCallFailed(ToolUseBlock toolUse, Throwable error, long durationMs) {
        String toolCallId = toolUse != null ? toolUse.getId() : null;
        String toolName = toolUse != null ? toolUse.getName() : "unknown";
        synchronized (lock) {
            if (finished || !unfinishedTools.containsKey(toolCallId)) {
                return;
            }
            unfinishedTools.remove(toolCallId);
            String message = error != null ? error.getClass().getSimpleName() + ": " + error.getMessage() : "unknown";
            ObjectNode payload = mapper.createObjectNode();
            payload.put("toolName", toolName);
            payload.put("durationMs", durationMs);
            payload.put("error", truncate(message, 1000));
            payload.put("resultText", truncate("工具调用失败：" + message, settings.maxToolOutputChars()));
            payload.put("executed", true);
            enqueue(SessionEventType.TOOL_CALL_FAILED, null, toolCallId, true, payload);
        }
    }

    /**
     * Run 结束：没有未完成的工具调用时先写 CHECKPOINT，再写 RUN_FINISHED（等待落盘，尽力而为）
     *
     * @param status      终态（Trace 的状态）
     * @param outputText  最终回复（截断存档）
     */
    public void finish(String status, String outputText) {
        CompletableFuture<Void> step;
        synchronized (lock) {
            if (finished) {
                return;
            }
            finished = true;
            if (pendingInfo == null) {
                return;
            }
            if (unfinishedTools.isEmpty()) {
                ObjectNode checkpoint = mapper.createObjectNode();
                checkpoint.put("afterSeq", seq);
                checkpoint.put("modelCalls", modelCalls);
                checkpoint.put("toolCalls", toolCalls);
                enqueue(SessionEventType.CHECKPOINT, null, null, false, checkpoint);
            }
            ObjectNode payload = mapper.createObjectNode();
            payload.put("status", status);
            payload.put("modelCalls", modelCalls);
            payload.put("toolCalls", toolCalls);
            payload.put("incomplete", incomplete);
            ArrayNode pending = payload.putArray("unfinishedToolCalls");
            unfinishedTools.forEach((id, name) -> {
                ObjectNode item = pending.addObject();
                item.put("toolCallId", id);
                item.put("toolName", name);
            });
            if (outputText != null) {
                payload.put("outputText", truncate(outputText, 4000));
            }
            step = enqueue(SessionEventType.RUN_FINISHED, null, null, false, payload);
        }
        awaitQuietly(step, SessionEventType.RUN_FINISHED, settings.finishTimeoutMs());
    }

    /** 轨迹不完整（有事件没写进去或被降级）：不能用于续跑 */
    public boolean isIncomplete() {
        synchronized (lock) {
            return incomplete;
        }
    }

    /** 已分配的 Run 序号（首次落盘之后才有） */
    public int runNo() {
        SessionRunInfo info = openedInfo;
        return info != null ? info.runNo() : 0;
    }

    // ==================== 内部：排队与落盘 ====================

    /** 调用方持有 lock；首次调用时取归属并排入 RUN_STARTED（续跑是 RUN_RESUMED） */
    private boolean ensureOpen() {
        if (pendingInfo != null) {
            return true;
        }
        Origin o = origin.get();
        if (o == null || o.info() == null) {
            return false;
        }
        pendingInfo = o.info();
        ObjectNode payload = mapper.createObjectNode();
        ObjectNode agent = payload.putObject("agent");
        putIfPresent(agent, "id", o.info().agentId());
        putIfPresent(agent, "name", o.info().agentName());
        putIfPresent(agent, "type", o.info().agentType());
        if (o.inputText() != null) {
            payload.put("inputText", truncate(o.inputText(), 4000));
        }
        boolean resumed = o.info().resumedFromRunId() != null;
        if (resumed) {
            payload.put("resumedFromRunId", o.info().resumedFromRunId());
            putIfPresent(payload, "resumedBy", o.info().resumedBy());
        }
        enqueue(resumed ? SessionEventType.RUN_RESUMED : SessionEventType.RUN_STARTED, null, null, false, payload);
        return true;
    }

    /** 调用方持有 lock：分配 seq 并排到串行链上；返回这一步的 future（失败向上传递，链本身不断） */
    private CompletableFuture<Void> enqueue(String type, String messageId, String toolCallId,
                                            boolean modelVisible, ObjectNode payload) {
        int eventSeq = ++seq;
        String json = cap(type, payload);
        SessionEventRecord record = new SessionEventRecord(eventSeq, type, messageId, toolCallId, modelVisible, json);
        SessionRunInfo toOpen = pendingInfo;
        CompletableFuture<Void> step = chain.thenRunAsync(() -> {
            if (writeFailed.get()) {
                return;
            }
            if (openedInfo == null) {
                openedInfo = toOpen.withRunNo(sink.openRun(toOpen));
            }
            sink.append(openedInfo, List.of(record));
        });
        chain = step.handle((unused, error) -> null);
        // 没人等待的步骤也要有人看见失败：否则缺口之后的写前日志会被当成可靠
        step.whenComplete((unused, error) -> {
            if (error != null) {
                markWriteFailed(type, error);
            }
        });
        return step;
    }

    private void await(CompletableFuture<Void> step, long timeoutMs, String what) {
        try {
            step.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            markWriteFailed(what, e);
            throw new WriteAheadFailed("事件日志写入超时（" + timeoutMs + "ms）: " + what, e);
        } catch (ExecutionException e) {
            markWriteFailed(what, e.getCause());
            throw new WriteAheadFailed("事件日志写入失败: " + what + " - " + messageOf(e.getCause()), e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            markWriteFailed(what, e);
            throw new WriteAheadFailed("事件日志写入被中断: " + what, e);
        }
    }

    private void awaitQuietly(CompletableFuture<Void> step, String what) {
        awaitQuietly(step, what, settings.walTimeoutMs());
    }

    private void awaitQuietly(CompletableFuture<Void> step, String what, long timeoutMs) {
        if (step == null) {
            return;
        }
        try {
            await(step, timeoutMs, what);
        } catch (WriteAheadFailed e) {
            log.warn("事件日志写入失败（不影响执行，本次 Run 不能用于续跑）: event={}, error={}", what, e.getMessage());
        }
    }

    /** 调用方持有 lock：写前日志没落成的调用不算"已开始" */
    private void retract(String toolCallId) {
        synchronized (lock) {
            unfinishedTools.remove(toolCallId);
            incomplete = true;
        }
    }

    private void markWriteFailed(String what, Throwable cause) {
        if (writeFailed.compareAndSet(false, true)) {
            synchronized (lock) {
                incomplete = true;
            }
            log.warn("事件日志写入失败，本次 Run 之后的事件不再写入（不能用于续跑）: event={}, error={}",
                    what, messageOf(cause));
        }
    }

    /** 调用方持有 lock：单条事件超限时降级；先丢工具清单，还不行就只留一条降级说明 */
    private String cap(String type, ObjectNode payload) {
        String json = payload.toString();
        if (json.length() <= settings.maxPayloadChars()) {
            return json;
        }
        if (payload.has("tools")) {
            payload.remove("tools");
            payload.put("toolsOmitted", true);
            json = payload.toString();
            if (json.length() <= settings.maxPayloadChars()) {
                return json;
            }
        }
        incomplete = true;
        ObjectNode degraded = mapper.createObjectNode();
        degraded.put(TRUNCATED_FIELD, true);
        degraded.put("eventType", type);
        degraded.put("chars", json.length());
        degraded.put("limit", settings.maxPayloadChars());
        return degraded.toString();
    }

    /** 调用方持有 lock：工具清单只在变化时随事件带出 */
    private ObjectNode toolsPayload(List<ToolSchema> tools) {
        ArrayNode schemas = mapper.createArrayNode();
        if (tools != null) {
            for (ToolSchema tool : tools) {
                ObjectNode schema = schemas.addObject();
                schema.put("name", tool.getName());
                schema.put("description", truncate(tool.getDescription(), 500));
                if (tool.getParameters() != null) {
                    schema.set("parameters", trimmed(mapper.valueToTree(tool.getParameters())));
                }
            }
        }
        String hash = JournalMsgCodec.sha256(schemas.toString());
        if (hash.equals(previousToolsHash)) {
            return null;
        }
        previousToolsHash = hash;
        ObjectNode node = mapper.createObjectNode();
        node.put("hash", hash);
        node.set("schemas", schemas);
        return node;
    }

    private JsonNode trimmed(JsonNode node) {
        if (node != null) {
            codec.trim(node);
        }
        return node;
    }

    /** 工具结果进入模型可见上下文的文本（各文本块拼接；非文本块给 JSON） */
    static String resultTextOf(ToolResultBlock result) {
        if (result == null || result.getOutput() == null || result.getOutput().isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (var block : result.getOutput()) {
            if (block == null) {
                continue;
            }
            if (text.length() > 0) {
                text.append('\n');
            }
            text.append(block instanceof TextBlock textBlock && textBlock.getText() != null
                    ? textBlock.getText() : String.valueOf(block));
        }
        return text.toString();
    }

    private static int commonPrefix(List<String> a, List<String> b) {
        int n = Math.min(a.size(), b.size());
        int i = 0;
        while (i < n && a.get(i).equals(b.get(i))) {
            i++;
        }
        return i;
    }

    private static void putIfPresent(ObjectNode node, String field, Object value) {
        if (value != null) {
            node.put(field, String.valueOf(value));
        }
    }

    static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, Math.max(0, max - 1)) + "…";
    }

    private static String messageOf(Throwable error) {
        return error != null ? error.getClass().getSimpleName() + ": " + error.getMessage() : "unknown";
    }
}
