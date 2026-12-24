package io.lumina.agent.journal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从事件日志还原模型可见上下文（续跑与轨迹查看共用）
 *
 * <p>还原规则：最近一次 MODEL_INPUT 给出那一刻的完整输入（全量或"保留前 keep 条 + 增量"）；
 * 它之后发生的消息——模型给出的助手消息、各工具调用的结果——按事件顺序接在后面。
 * 已经进入过下一次 MODEL_INPUT 的内容不再重放（增量里已经带着）。
 *
 * <p>中断留下的缺口：助手消息里有工具调用块、却没有任何结果事件的，是"可能执行过、结果未知"的调用——
 * 补一条结果未知的结果消息（标 {@link #GAP_UNKNOWN}），并列入 {@link ToolGap} 交给续跑策略处理。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class SessionProjection {

    /** 结果未知时补进上下文的工具结果文本 */
    public static final String UNKNOWN_RESULT_TEXT =
            "[系统] 上一次执行在这次工具调用完成前中断，执行结果未知。不要假设它已经成功；"
                    + "在确认结果之前，不要重复执行有副作用的操作。";
    /** 意图还没写进日志就中断了：这次调用确定没有执行 */
    public static final String NOT_STARTED_RESULT_TEXT =
            "[系统] 上一次执行在这次工具调用开始前中断，调用未执行。";
    /** 执行还在进行中：这次调用已经开始了，结果还没有返回 */
    public static final String IN_FLIGHT_RESULT_TEXT =
            "[系统] 这次工具调用正在执行，结果还没有返回。";

    /** 补进来的消息上的标记键 */
    public static final String METADATA_REPLAY = "lumina_journal_replay";
    /** 这条工具结果是补出来的（不是真实结果）：值是缺口类型 */
    public static final String METADATA_GAP = "lumina_journal_gap";

    /** 意图已落盘、没有任何结果事件：可能已执行、可能未执行 */
    public static final String GAP_UNKNOWN = "unknown";
    /** 意图没有落盘：确定未执行 */
    public static final String GAP_NOT_STARTED = "not_started";
    /** 执行还在进行：这次调用已经开始了，结果还没有返回（只在查看进行中的执行时出现） */
    public static final String GAP_IN_FLIGHT = "in_flight";

    /** 悬空工具调用的处理结果 */
    public record ToolGap(String toolCallId, String toolName, String outcome, String detail) {
    }

    /**
     * @param messages         还原出的模型可见消息（含开头的系统消息，调用方按需去掉）
     * @param complete         轨迹是否完整到可以原样重放
     * @param incompleteReason 不完整的原因
     * @param gaps             结果未知的工具调用
     * @param droppedBlocks    因超长被截断、无法原样重放的内容块数
     */
    public record Result(List<Msg> messages, boolean complete, String incompleteReason,
                         List<ToolGap> gaps, int droppedBlocks) {

        /** 能否作为续跑的上下文 */
        public boolean resumable() {
            return complete && !messages.isEmpty();
        }
    }

    private SessionProjection() {
    }

    public static Result derive(List<SessionEventRecord> events, JournalMsgCodec codec) {
        return derive(events, codec, false);
    }

    /**
     * @param inFlight 这次执行还在进行中（推理链页看执行中的 Trace 时为 true）：写了意图还没有结果的调用
     *                 按"正在执行"补位（{@link #GAP_IN_FLIGHT}），而不是"结果未知"。续跑一律按中断处理
     */
    public static Result derive(List<SessionEventRecord> events, JournalMsgCodec codec, boolean inFlight) {
        ObjectMapper mapper = codec.mapper();
        List<Msg> context = new ArrayList<>();
        Map<String, String> toolCallsWithoutResult = new LinkedHashMap<>();
        // 最近一次模型输入之后已写下意图的调用：有它 = 结果未知；没有它 = 确定没执行
        java.util.Set<String> startedSinceInput = new java.util.HashSet<>();
        List<ToolGap> gaps = new ArrayList<>();
        boolean complete = true;
        String reason = null;
        int dropped = 0;
        boolean haveInput = false;

        for (SessionEventRecord event : events) {
            JsonNode payload = parse(mapper, event.payload());
            if (payload == null) {
                complete = false;
                reason = "事件 " + event.seq() + " 的载荷无法解析";
                continue;
            }
            dropped += countMarkers(payload);
            switch (event.type()) {
                case SessionEventType.MODEL_INPUT -> {
                    if (payload.path(RunJournal.TRUNCATED_FIELD).asBoolean(false)) {
                        complete = false;
                        reason = "模型输入（事件 " + event.seq() + "）超过存储上限，无法原样重放";
                        break;
                    }
                    List<Msg> messages = codec.fromJson(payload.path("messages"));
                    boolean full = payload.path("call").asInt(1) == 1 || !haveInput;
                    if (full) {
                        context = new ArrayList<>(messages);
                    } else {
                        int keep = Math.min(payload.path("keep").asInt(0), context.size());
                        context = new ArrayList<>(context.subList(0, keep));
                        context.addAll(messages);
                    }
                    haveInput = true;
                    // 这次输入里已经带着之前所有工具调用的结果
                    toolCallsWithoutResult.clear();
                    startedSinceInput.clear();
                }
                case SessionEventType.MODEL_CALL_FINISHED -> {
                    JsonNode messageNode = payload.get("message");
                    if (messageNode == null || !messageNode.isObject()) {
                        break;
                    }
                    List<Msg> assistant = codec.fromJson(wrap(mapper, messageNode));
                    if (assistant.isEmpty()) {
                        break;
                    }
                    Msg message = assistant.get(0);
                    context.add(message);
                    for (ToolUseBlock toolUse : message.getContentBlocks(ToolUseBlock.class)) {
                        toolCallsWithoutResult.put(toolUse.getId(), toolUse.getName());
                    }
                }
                case SessionEventType.TOOL_CALL_STARTED -> {
                    toolCallsWithoutResult.putIfAbsent(event.toolCallId(), payload.path("toolName").asText("unknown"));
                    startedSinceInput.add(event.toolCallId());
                }
                case SessionEventType.TOOL_CALL_FINISHED -> {
                    String toolCallId = event.toolCallId();
                    context.add(toolMessage(toolCallId, payload.path("toolName").asText("unknown"),
                            payload.path("resultText").asText(""), stateOf(payload.path("state").asText("SUCCESS")),
                            Map.of(METADATA_REPLAY, true)));
                    toolCallsWithoutResult.remove(toolCallId);
                }
                case SessionEventType.TOOL_CALL_FAILED -> {
                    String toolCallId = event.toolCallId();
                    context.add(toolMessage(toolCallId, payload.path("toolName").asText("unknown"),
                            payload.path("resultText").asText("工具调用失败"),
                            ToolResultState.ERROR, Map.of(METADATA_REPLAY, true)));
                    toolCallsWithoutResult.remove(toolCallId);
                }
                default -> {
                    // RUN_STARTED / RUN_RESUMED / CHECKPOINT / POLICY_ACTION / RUN_FINISHED 不改变上下文
                }
            }
        }

        if (dropped > 0) {
            complete = false;
            reason = dropped + " 个内容块因超长被截断，无法原样重放";
        }
        for (Map.Entry<String, String> call : toolCallsWithoutResult.entrySet()) {
            String toolCallId = call.getKey();
            String toolName = call.getValue();
            boolean started = startedSinceInput.contains(toolCallId);
            boolean pending = started && inFlight;
            String outcome = pending ? GAP_IN_FLIGHT : started ? GAP_UNKNOWN : GAP_NOT_STARTED;
            context.add(toolMessage(toolCallId, toolName,
                    pending ? IN_FLIGHT_RESULT_TEXT
                            : started ? UNKNOWN_RESULT_TEXT : NOT_STARTED_RESULT_TEXT,
                    pending ? ToolResultState.RUNNING : ToolResultState.INTERRUPTED,
                    Map.of(METADATA_REPLAY, true, METADATA_GAP, outcome)));
            gaps.add(new ToolGap(toolCallId, toolName, outcome, pending
                    ? "工具调用已开始，结果还没有返回"
                    : started
                    ? "工具调用意图已落盘，没有任何结果事件：可能已执行、可能未执行"
                    : "工具调用意图没有落盘：调用未执行"));
        }
        return new Result(List.copyOf(context), complete, reason, List.copyOf(gaps), dropped);
    }

    private static Msg toolMessage(String toolCallId, String toolName, String text,
                                   ToolResultState state, Map<String, Object> metadata) {
        TextBlock textBlock = TextBlock.builder().text(text).build();
        ToolResultBlock block = new ToolResultBlock(toolCallId, toolName,
                List.<ContentBlock>of(textBlock), metadata, state);
        return Msg.builder().role(MsgRole.TOOL).name(toolName).content(List.of(block)).build();
    }

    private static ToolResultState stateOf(String name) {
        try {
            return ToolResultState.valueOf(name);
        } catch (IllegalArgumentException | NullPointerException e) {
            return ToolResultState.SUCCESS;
        }
    }

    private static JsonNode wrap(ObjectMapper mapper, JsonNode message) {
        return mapper.createArrayNode().add(message);
    }

    private static JsonNode parse(ObjectMapper mapper, String json) {
        try {
            JsonNode node = mapper.readTree(json);
            return node != null && node.isObject() ? node : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 载荷里被截断的内容块数（任意深度的截断标记） */
    private static int countMarkers(JsonNode node) {
        int count = 0;
        if (node.isObject()) {
            if (node.has(JournalMsgCodec.TRUNCATED)) {
                return 1;
            }
            for (JsonNode child : node) {
                count += countMarkers(child);
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) {
                count += countMarkers(child);
            }
        }
        return count;
    }
}
