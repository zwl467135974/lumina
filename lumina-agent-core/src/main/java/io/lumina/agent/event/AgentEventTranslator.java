package io.lumina.agent.event;

import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.AllToolsDeniedEvent;
import io.agentscope.core.event.CustomEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.ExternalExecutionResultEvent;
import io.agentscope.core.event.HintBlockEvent;
import io.agentscope.core.event.RequireExternalExecutionEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.RequestStopEvent;
import io.agentscope.core.event.SubagentExposedEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.event.TextBlockStartEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockEndEvent;
import io.agentscope.core.event.ThinkingBlockStartEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallEndEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultDataDeltaEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultStartEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.event.UserConfirmResultEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatUsage;
import io.lumina.agent.model.ExecuteResult;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * AgentScope 细粒度事件 → Lumina {@link AgentEvent} 翻译器
 *
 * <p>唯一翻译点：AgentScope 的事件只在这里被翻译成 Lumina 自己的事件词汇，下游协议
 * （旧 SSE 的 {@code StreamChunk}、AG-UI）都从 {@link AgentEvent} 投影，不再各自解析 SDK 类型。
 *
 * <p>事件源是 AgentScope 2.0 的 {@code ReActAgent#streamEvents()}：文本块、思考块、工具调用、工具结果
 * 各自有独立的 START/DELTA/END 事件，增量即增量、终态即终态。已废弃的 {@code Flux<Event>} 粗粒度流
 * 不在主代码中使用——它的"最后一片"会重发全文，且无法区分正文与思考。
 *
 * <p>映射：
 * <ul>
 *   <li>TEXT_BLOCK_* → TEXT_MESSAGE_START / TEXT_MESSAGE_CONTENT（增量）/ TEXT_MESSAGE_END</li>
 *   <li>THINKING_BLOCK_* → REASONING_START / REASONING_MESSAGE_* / REASONING_END</li>
 *   <li>TOOL_CALL_* → TOOL_CALL_START / TOOL_CALL_ARGS / TOOL_CALL_END</li>
 *   <li>TOOL_RESULT_* → 文本增量累积，TOOL_RESULT_END 时发 TOOL_CALL_RESULT；中间增量以
 *       CUSTOM({@link #TOOL_RESULT_CHUNK}) 透出</li>
 *   <li>AGENT_RESULT → TEXT_MESSAGE_CONTENT（{@code last=true}，携带完整终态文本与 token 用量）</li>
 *   <li>子 Agent 事件（带 source）归入过程：正文/思考增量按推理输出，结果为 CUSTOM({@link #SUBAGENT_RESULT}），
 *       不会被当作最终回答</li>
 *   <li>其余控制事件 → CUSTOM（name 为 AgentScope 事件类型名）</li>
 * </ul>
 *
 * <p>AgentScope 的块 ID 是常量（文本块恒为 {@code "text"}、思考块恒为 {@code "thinking"}），不能作为
 * 消息标识；本类在每次块 START 时生成唯一 messageId，START/DELTA/END 三段共用。
 *
 * <p>有状态：一次流式执行使用一个实例（流内顺序调用，非线程安全）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class AgentEventTranslator {

    /** 流式工具结果中间增量的 CUSTOM 名称（旧协议分片类型同名） */
    public static final String TOOL_RESULT_CHUNK = "TOOL_RESULT_CHUNK";

    /** 子 Agent 一次调用完成的结果（过程事件，不是最终回答） */
    public static final String SUBAGENT_RESULT = "SUBAGENT_RESULT";

    /** 工具结果文本累积：toolCallId → 已累积文本 */
    private final Map<String, StringBuilder> toolResultText = new HashMap<>();

    /** 当前打开的文本块：每次 START 重新生成 */
    private String currentTextBlockId;

    private final StringBuilder currentText = new StringBuilder();

    /** 当前打开的思考块：每次 START 重新生成 */
    private String currentThinkingBlockId;

    /** 最近一个完成的文本块：终态文本与它一致时复用其 messageId */
    private String lastCompletedTextId;

    private String lastCompletedText = "";

    private int blockSeq;

    private int resultSeq;

    /**
     * 翻译一个 AgentScope 事件为 0..n 个 Lumina 事件
     */
    public List<AgentEvent> translate(io.agentscope.core.event.AgentEvent event) {
        if (event == null) {
            return List.of();
        }
        String source = hasText(event.getSource()) ? event.getSource() : null;
        if (source != null) {
            return translateSubagent(event, source);
        }
        if (event instanceof TextBlockStartEvent) {
            return openTextBlock();
        }
        if (event instanceof TextBlockDeltaEvent e) {
            return appendText(e.getDelta());
        }
        if (event instanceof TextBlockEndEvent) {
            return closeTextBlock();
        }
        if (event instanceof ThinkingBlockStartEvent) {
            return openThinkingBlock();
        }
        if (event instanceof ThinkingBlockDeltaEvent e) {
            return appendThinking(e.getDelta());
        }
        if (event instanceof ThinkingBlockEndEvent) {
            return closeThinkingBlock();
        }
        if (event instanceof AgentResultEvent result) {
            return translateResult(result);
        }
        List<AgentEvent> events = new ArrayList<>(2);
        translateTool(event, null, events);
        translateControl(event, events);
        return events;
    }

    // ==================== 正文块 ====================

    private List<AgentEvent> openTextBlock() {
        List<AgentEvent> events = new ArrayList<>(1);
        if (currentTextBlockId == null) {
            currentTextBlockId = nextBlockId("text");
            currentText.setLength(0);
            events.add(new AgentEvent.TextMessageStart(currentTextBlockId, "assistant"));
        }
        return events;
    }

    private List<AgentEvent> appendText(String delta) {
        if (!hasText(delta)) {
            return List.of();
        }
        List<AgentEvent> events = openTextBlock();
        currentText.append(delta);
        events.add(new AgentEvent.TextMessageContent(currentTextBlockId, delta));
        return events;
    }

    private List<AgentEvent> closeTextBlock() {
        if (currentTextBlockId == null) {
            return List.of();
        }
        lastCompletedTextId = currentTextBlockId;
        lastCompletedText = currentText.toString();
        currentTextBlockId = null;
        return List.of(new AgentEvent.TextMessageEnd(lastCompletedTextId));
    }

    /**
     * AGENT_RESULT → 终态文本（{@code last=true}）。终态文本与最近一个完成的正文块一致时复用其 messageId，
     * 下游据此识别"已流式输出过的终态"而不重复输出
     */
    private List<AgentEvent> translateResult(AgentResultEvent event) {
        Msg result = event.getResult();
        String text = textContent(result);
        String messageId;
        if (lastCompletedTextId != null && !lastCompletedText.isEmpty()
                && normalize(lastCompletedText).equals(normalize(text))) {
            messageId = lastCompletedTextId;
        } else {
            resultSeq++;
            messageId = "result-" + resultSeq;
        }
        lastCompletedTextId = null;
        lastCompletedText = "";
        return List.of(new AgentEvent.TextMessageContent(messageId, text, true, extractTokenUsage(result)));
    }

    // ==================== 思考块 ====================

    private List<AgentEvent> openThinkingBlock() {
        List<AgentEvent> events = new ArrayList<>(2);
        if (currentThinkingBlockId == null) {
            currentThinkingBlockId = nextBlockId("thinking");
            events.add(new AgentEvent.ReasoningStart(currentThinkingBlockId));
            events.add(new AgentEvent.ReasoningMessageStart(currentThinkingBlockId, "reasoning"));
        }
        return events;
    }

    private List<AgentEvent> appendThinking(String delta) {
        if (!hasText(delta)) {
            return List.of();
        }
        List<AgentEvent> events = openThinkingBlock();
        events.add(new AgentEvent.ReasoningMessageContent(currentThinkingBlockId, delta, false));
        return events;
    }

    private List<AgentEvent> closeThinkingBlock() {
        if (currentThinkingBlockId == null) {
            return List.of();
        }
        String id = currentThinkingBlockId;
        currentThinkingBlockId = null;
        return List.of(new AgentEvent.ReasoningMessageEnd(id), new AgentEvent.ReasoningEnd(id));
    }

    // ==================== 工具调用 / 工具结果 ====================

    /**
     * 工具调用与工具结果事件；{@code source} 非空表示子 Agent（ID 加前缀以免与父 Agent 冲突）
     */
    private void translateTool(io.agentscope.core.event.AgentEvent event, String source, List<AgentEvent> events) {
        if (event instanceof ToolCallStartEvent e) {
            String id = scoped(callId(e.getToolCallId(), event), source);
            events.add(new AgentEvent.ToolCallStart(id, e.getToolCallName()));
        } else if (event instanceof ToolCallDeltaEvent e) {
            if (hasText(e.getDelta())) {
                events.add(new AgentEvent.ToolCallArgs(scoped(callId(e.getToolCallId(), event), source), e.getDelta()));
            }
        } else if (event instanceof ToolCallEndEvent e) {
            events.add(new AgentEvent.ToolCallEnd(scoped(callId(e.getToolCallId(), event), source)));
        } else if (event instanceof ToolResultStartEvent e) {
            toolResultText.put(scoped(callId(e.getToolCallId(), event), source), new StringBuilder());
        } else if (event instanceof ToolResultTextDeltaEvent e) {
            String id = scoped(callId(e.getToolCallId(), event), source);
            toolResultText.computeIfAbsent(id, k -> new StringBuilder()).append(e.getDelta());
            if (source == null) {
                // 子 Agent 的流式工具结果增量不再单独下发，避免父流被过程细节淹没
                events.add(new AgentEvent.Custom(TOOL_RESULT_CHUNK,
                        new ToolEventPayload(id, e.getToolCallName(), e.getDelta(), null), false));
            }
        } else if (event instanceof ToolResultDataDeltaEvent) {
            // 二进制/结构化数据增量无法表达为文本，不进入文本事件流
        } else if (event instanceof ToolResultEndEvent e) {
            String id = scoped(callId(e.getToolCallId(), event), source);
            StringBuilder buffer = toolResultText.remove(id);
            events.add(new AgentEvent.ToolCallResult(id, id, buffer != null ? buffer.toString() : ""));
        }
    }

    // ==================== 控制事件 ====================

    /**
     * 其余控制事件 → CUSTOM（name 为 AgentScope 事件类型名）。AGENT_START / AGENT_END / MODEL_CALL_* /
     * DATA_BLOCK_* 不进入文本事件流：运行生命周期由协议层（RUN_STARTED/RUN_FINISHED）表达
     */
    private static void translateControl(io.agentscope.core.event.AgentEvent event, List<AgentEvent> events) {
        if (event instanceof HintBlockEvent e) {
            events.add(new AgentEvent.Custom("HINT", e.getHint(), false));
        } else if (event instanceof CustomEvent e) {
            events.add(new AgentEvent.Custom(hasText(e.getName()) ? e.getName() : "CUSTOM", e.getValue(), false));
        } else if (event instanceof ExceedMaxItersEvent e) {
            events.add(new AgentEvent.Custom("EXCEED_MAX_ITERS",
                    "maxIters=" + e.getMaxIters() + ", currentIter=" + e.getCurrentIter(), false));
        } else if (event instanceof AllToolsDeniedEvent e) {
            events.add(new AgentEvent.Custom("ALL_TOOLS_DENIED", toolNames(e.getDeniedToolCalls()), false));
        } else if (event instanceof RequestStopEvent e) {
            events.add(new AgentEvent.Custom("REQUEST_STOP", String.valueOf(e.getReason()), false));
        } else if (event instanceof RequireUserConfirmEvent e) {
            events.add(new AgentEvent.Custom("REQUIRE_USER_CONFIRM", toolNames(e.getToolCalls()), false));
        } else if (event instanceof RequireExternalExecutionEvent e) {
            events.add(new AgentEvent.Custom("REQUIRE_EXTERNAL_EXECUTION", toolNames(e.getToolCalls()), false));
        } else if (event instanceof UserConfirmResultEvent e) {
            events.add(new AgentEvent.Custom("USER_CONFIRM_RESULT",
                    e.getConfirmResults() == null ? "" : e.getConfirmResults().stream()
                            .map(c -> c.getToolCall() != null && c.getToolCall().getName() != null
                                    ? c.getToolCall().getName() : "?")
                            .collect(Collectors.joining(",")), false));
        } else if (event instanceof ExternalExecutionResultEvent e) {
            events.add(new AgentEvent.Custom("EXTERNAL_EXECUTION_RESULT",
                    e.getToolResults() == null ? "" : e.getToolResults().stream()
                            .map(AgentEventTranslator::toolResultName)
                            .collect(Collectors.joining(",")), false));
        } else if (event instanceof SubagentExposedEvent e) {
            events.add(new AgentEvent.Custom("SUBAGENT_EXPOSED", e.getLabel(), false));
        }
    }

    // ==================== 子 Agent ====================

    /**
     * 子 Agent（带 source）的事件全部归入过程输出：正文与思考增量都按推理消息下发，
     * 结果为 CUSTOM({@link #SUBAGENT_RESULT})——子 Agent 的返回不是父 Agent 的最终回答
     */
    private List<AgentEvent> translateSubagent(io.agentscope.core.event.AgentEvent event, String source) {
        if (event instanceof AgentResultEvent result) {
            return List.of(new AgentEvent.Custom(SUBAGENT_RESULT, textContent(result.getResult()), true));
        }
        if (event instanceof TextBlockDeltaEvent e) {
            return hasText(e.getDelta())
                    ? List.of(new AgentEvent.ReasoningMessageContent(scoped("text", source), e.getDelta(), false))
                    : List.of();
        }
        if (event instanceof ThinkingBlockDeltaEvent e) {
            return hasText(e.getDelta())
                    ? List.of(new AgentEvent.ReasoningMessageContent(scoped("thinking", source), e.getDelta(), false))
                    : List.of();
        }
        if (event instanceof TextBlockStartEvent || event instanceof TextBlockEndEvent
                || event instanceof ThinkingBlockStartEvent || event instanceof ThinkingBlockEndEvent) {
            return List.of();
        }
        List<AgentEvent> events = new ArrayList<>(2);
        translateTool(event, source, events);
        translateControl(event, events);
        return events;
    }

    private String nextBlockId(String prefix) {
        blockSeq++;
        return prefix + "-" + blockSeq;
    }

    /**
     * 终态文本由多个文本块以换行拼接，而增量是逐块直出；比较时忽略换行
     */
    static String normalize(String text) {
        return text == null ? "" : text.replace("\r", "").replace("\n", "");
    }

    private static String textContent(Msg message) {
        if (message == null) {
            return "";
        }
        try {
            String text = message.getTextContent();
            return text != null ? text : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static String callId(String toolCallId, io.agentscope.core.event.AgentEvent event) {
        return hasText(toolCallId) ? toolCallId : event.getId();
    }

    private static String scoped(String id, String source) {
        return source == null ? id : source + ":" + id;
    }

    private static String toolNames(List<ToolUseBlock> calls) {
        return calls == null ? "" : calls.stream()
                .map(ToolUseBlock::getName)
                .collect(Collectors.joining(","));
    }

    private static String toolResultName(ToolResultBlock block) {
        return block != null && block.getName() != null ? block.getName() : "?";
    }

    /**
     * 从 AgentScope 响应中提取 Token 用量
     */
    static ExecuteResult.TokenUsage extractTokenUsage(Msg message) {
        try {
            ChatUsage usage = message != null ? message.getChatUsage() : null;
            if (usage != null) {
                ExecuteResult.TokenUsage tokenUsage = new ExecuteResult.TokenUsage();
                tokenUsage.setPromptTokens(usage.getInputTokens());
                tokenUsage.setCompletionTokens(usage.getOutputTokens());
                tokenUsage.setTotalTokens(usage.getTotalTokens());
                return tokenUsage;
            }
        } catch (Exception e) {
            // 提取失败不影响主流程
        }
        return null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
