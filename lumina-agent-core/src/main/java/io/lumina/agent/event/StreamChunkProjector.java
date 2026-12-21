package io.lumina.agent.event;

import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;

/**
 * AgentEvent → 旧 SSE 协议 StreamChunk 投影
 *
 * <p>旧协议的事件类型统一使用 Lumina 自己的 {@link StreamEventType} 常量：
 * TEXT_MESSAGE_CONTENT → FINAL（携带 last / tokenUsage）；REASONING_MESSAGE_CONTENT → REASONING_CHUNK；
 * TOOL_CALL_RESULT → TOOL_RESULT；CUSTOM(name) → StreamChunk(name, value)；
 * 生命周期/结构化边界事件（RUN_*、*_START/END、TOOL_CALL_START/ARGS/END）不产生旧协议分片。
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
            return new StreamChunk(StreamEventType.FINAL, content.delta(), content.last(), content.tokenUsage());
        }
        if (event instanceof AgentEvent.ReasoningMessageContent reasoning) {
            return new StreamChunk(StreamEventType.REASONING_CHUNK, reasoning.delta(), reasoning.last());
        }
        if (event instanceof AgentEvent.ToolCallResult result) {
            return new StreamChunk(StreamEventType.TOOL_RESULT, result.content(), false);
        }
        if (event instanceof AgentEvent.Custom custom) {
            Object value = custom.value();
            return new StreamChunk(custom.name(), value != null ? String.valueOf(value) : "", custom.last());
        }
        return null;
    }
}
