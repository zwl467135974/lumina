package io.lumina.agent.event;

import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;

/**
 * AgentEvent → 旧 SSE 协议 StreamChunk 投影
 *
 * <p>旧协议的事件类型统一使用 Lumina 自己的 {@link StreamEventType} 常量：
 * <ul>
 *   <li>正文增量 → TEXT_CHUNK；终态文本（{@code last=true}，带 tokenUsage）→ FINAL</li>
 *   <li>思考增量 → REASONING_CHUNK</li>
 *   <li>工具调用开始/参数/结束 → TOOL_CALL_START / TOOL_CALL_ARGS / TOOL_CALL_END（JSON 载荷）</li>
 *   <li>工具结果 → TOOL_RESULT（JSON 载荷）；流式结果增量 → TOOL_RESULT_CHUNK（JSON 载荷）</li>
 *   <li>CUSTOM(name) → StreamChunk(name, value)；value 为字符串时原样下发，否则序列化为 JSON</li>
 *   <li>消息边界事件（TEXT_MESSAGE_START/END、REASONING_*START/END）与 run 生命周期事件不产生旧协议分片</li>
 * </ul>
 *
 * <p>终态（FINAL）会与其前的正文增量重复，这是旧协议"终态即完整回答"的契约（落库、记忆、成本都读 FINAL）；
 * 去重由展示方负责。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class StreamChunkProjector {

    private StreamChunkProjector() {
    }

    /**
     * 投影为旧协议分片；无需下发的边界事件返回 null
     */
    public static StreamChunk project(AgentEvent event) {
        if (event instanceof AgentEvent.TextMessageContent content) {
            return content.last()
                    ? new StreamChunk(StreamEventType.FINAL, content.delta(), true, content.tokenUsage())
                    : new StreamChunk(StreamEventType.TEXT_CHUNK, content.delta(), false);
        }
        if (event instanceof AgentEvent.ReasoningMessageContent reasoning) {
            return new StreamChunk(StreamEventType.REASONING_CHUNK, reasoning.delta(), reasoning.last());
        }
        if (event instanceof AgentEvent.ToolCallStart start) {
            return toolChunk(StreamEventType.TOOL_CALL_START,
                    new ToolEventPayload(start.toolCallId(), start.toolCallName(), null, null));
        }
        if (event instanceof AgentEvent.ToolCallArgs args) {
            return toolChunk(StreamEventType.TOOL_CALL_ARGS,
                    new ToolEventPayload(args.toolCallId(), null, args.delta(), null));
        }
        if (event instanceof AgentEvent.ToolCallEnd end) {
            return toolChunk(StreamEventType.TOOL_CALL_END,
                    new ToolEventPayload(end.toolCallId(), null, null, null));
        }
        if (event instanceof AgentEvent.ToolCallResult result) {
            return toolChunk(StreamEventType.TOOL_RESULT,
                    new ToolEventPayload(result.toolCallId(), null, null, result.content()));
        }
        if (event instanceof AgentEvent.Custom custom) {
            return new StreamChunk(custom.name(), stringify(custom.value()), custom.last());
        }
        return null;
    }

    private static StreamChunk toolChunk(String type, ToolEventPayload payload) {
        return new StreamChunk(type, payload.toJson(), false);
    }

    /**
     * CUSTOM 值：字符串原样下发，结构化值（{@link ToolEventPayload}、Map、List）序列化为 JSON
     */
    static String stringify(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof String text) {
            return text;
        }
        try {
            return io.lumina.agent.util.JsonUtils.OBJECT_MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }
}
