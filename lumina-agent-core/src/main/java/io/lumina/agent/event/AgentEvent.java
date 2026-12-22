package io.lumina.agent.event;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.lumina.agent.model.ExecuteResult;

/**
 * Agent 运行时事件信封（语义对齐 AG-UI 1.0 事件词汇表）
 *
 * <p>AgentScope 的细粒度事件（{@code ReActAgent#streamEvents()}）先经 {@link AgentEventTranslator} 翻译成本接口的封闭事件集合，
 * 再由下游按协议投影：旧 SSE 通道经 {@link StreamChunkProjector} 投影为 {@code StreamChunk}，
 * AG-UI 通道经 {@link AgUiEventEncoder} 编码为 AG-UI 事件 JSON。事件类型名（{@link #type()}）
 * 即 AG-UI 协议中的 {@code type} 字段，不再透传 AgentScope 的枚举名。
 *
 * <p>记录中带 {@link JsonIgnore} 的字段是旧协议投影所需的提示（如分片终态、token 用量），
 * 不会出现在 AG-UI 线格式里。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public sealed interface AgentEvent permits
        AgentEvent.RunStarted,
        AgentEvent.RunFinished,
        AgentEvent.RunError,
        AgentEvent.StepStarted,
        AgentEvent.StepFinished,
        AgentEvent.TextMessageStart,
        AgentEvent.TextMessageContent,
        AgentEvent.TextMessageEnd,
        AgentEvent.ToolCallStart,
        AgentEvent.ToolCallArgs,
        AgentEvent.ToolCallEnd,
        AgentEvent.ToolCallResult,
        AgentEvent.ReasoningStart,
        AgentEvent.ReasoningMessageStart,
        AgentEvent.ReasoningMessageContent,
        AgentEvent.ReasoningMessageEnd,
        AgentEvent.ReasoningEnd,
        AgentEvent.Custom {

    /**
     * AG-UI 事件类型（RUN_STARTED、TEXT_MESSAGE_CONTENT、TOOL_CALL_START 等）
     */
    String type();

    /** 一次 run 开始（threadId/runId 贯穿整个流） */
    record RunStarted(String threadId, String runId) implements AgentEvent {
        @Override
        public String type() {
            return "RUN_STARTED";
        }
    }

    /** 一次 run 正常结束 */
    record RunFinished(String threadId, String runId) implements AgentEvent {
        @Override
        public String type() {
            return "RUN_FINISHED";
        }
    }

    /** 一次 run 以错误终止 */
    record RunError(String message, String code) implements AgentEvent {
        @Override
        public String type() {
            return "RUN_ERROR";
        }
    }

    /** 步骤开始（如工具执行步骤） */
    record StepStarted(String stepName) implements AgentEvent {
        @Override
        public String type() {
            return "STEP_STARTED";
        }
    }

    /** 步骤结束 */
    record StepFinished(String stepName) implements AgentEvent {
        @Override
        public String type() {
            return "STEP_FINISHED";
        }
    }

    /** 文本消息开始 */
    record TextMessageStart(String messageId, String role) implements AgentEvent {
        public TextMessageStart(String messageId) {
            this(messageId, "assistant");
        }

        @Override
        public String type() {
            return "TEXT_MESSAGE_START";
        }
    }

    /**
     * 文本消息增量
     *
     * @param last       旧协议提示：是否为终态分片（AG-UI 不输出该字段）
     * @param tokenUsage 旧协议提示：Token 用量（仅最终结果携带，AG-UI 不输出该字段）
     */
    record TextMessageContent(String messageId, String delta,
                              @JsonIgnore boolean last,
                              @JsonIgnore ExecuteResult.TokenUsage tokenUsage) implements AgentEvent {
        public TextMessageContent(String messageId, String delta) {
            this(messageId, delta, false, null);
        }

        @Override
        public String type() {
            return "TEXT_MESSAGE_CONTENT";
        }
    }

    /** 文本消息结束 */
    record TextMessageEnd(String messageId) implements AgentEvent {
        @Override
        public String type() {
            return "TEXT_MESSAGE_END";
        }
    }

    /** 工具调用开始 */
    record ToolCallStart(String toolCallId, String toolCallName) implements AgentEvent {
        @Override
        public String type() {
            return "TOOL_CALL_START";
        }
    }

    /** 工具调用参数增量 */
    record ToolCallArgs(String toolCallId, String delta) implements AgentEvent {
        @Override
        public String type() {
            return "TOOL_CALL_ARGS";
        }
    }

    /** 工具调用参数结束 */
    record ToolCallEnd(String toolCallId) implements AgentEvent {
        @Override
        public String type() {
            return "TOOL_CALL_END";
        }
    }

    /** 工具调用结果 */
    record ToolCallResult(String messageId, String toolCallId, String content, String role) implements AgentEvent {
        public ToolCallResult(String messageId, String toolCallId, String content) {
            this(messageId, toolCallId, content, "tool");
        }

        @Override
        public String type() {
            return "TOOL_CALL_RESULT";
        }
    }

    /** 推理阶段开始 */
    record ReasoningStart(String messageId) implements AgentEvent {
        @Override
        public String type() {
            return "REASONING_START";
        }
    }

    /** 推理消息开始 */
    record ReasoningMessageStart(String messageId, String role) implements AgentEvent {
        public ReasoningMessageStart(String messageId) {
            this(messageId, "reasoning");
        }

        @Override
        public String type() {
            return "REASONING_MESSAGE_START";
        }
    }

    /**
     * 推理消息增量
     *
     * @param last 旧协议提示：是否为终态分片（AG-UI 不输出该字段）
     */
    record ReasoningMessageContent(String messageId, String delta,
                                   @JsonIgnore boolean last) implements AgentEvent {
        public ReasoningMessageContent(String messageId, String delta) {
            this(messageId, delta, false);
        }

        @Override
        public String type() {
            return "REASONING_MESSAGE_CONTENT";
        }
    }

    /** 推理消息结束 */
    record ReasoningMessageEnd(String messageId) implements AgentEvent {
        @Override
        public String type() {
            return "REASONING_MESSAGE_END";
        }
    }

    /** 推理阶段结束 */
    record ReasoningEnd(String messageId) implements AgentEvent {
        @Override
        public String type() {
            return "REASONING_END";
        }
    }

    /**
     * 自定义事件（AG-UI CUSTOM）
     *
     * @param last 旧协议提示：是否为终态分片（AG-UI 不输出该字段）
     */
    record Custom(String name, Object value, @JsonIgnore boolean last) implements AgentEvent {
        public Custom(String name, Object value) {
            this(name, value, false);
        }

        @Override
        public String type() {
            return "CUSTOM";
        }
    }
}
