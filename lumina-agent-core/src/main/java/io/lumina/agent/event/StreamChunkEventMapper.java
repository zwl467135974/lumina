package io.lumina.agent.event;

import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;

import java.util.List;

/**
 * 旧协议 StreamChunk → AgentEvent 适配
 *
 * <p>AG-UI 端点复用 {@code AgentService} 的完整执行管线（限流/预算/审计/记忆），
 * 拿到的是已投影的 {@code StreamChunk} 流；这里把 Lumina 自有的事件类型还原为
 * {@link AgentEvent}，再交给 {@link AgUiEventEncoder} 编码为 AG-UI 事件。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class StreamChunkEventMapper {

    private StreamChunkEventMapper() {
    }

    /**
     * 将 StreamChunk 映射为 AgentEvent（未知类型归入 CUSTOM，不丢载荷）
     *
     * @param chunk     旧协议分片
     * @param messageId 源消息 ID（由编码器映射为唯一输出 messageId）
     */
    public static List<AgentEvent> fromChunk(StreamChunk chunk, String messageId) {
        if (chunk == null) {
            return List.of();
        }
        String type = chunk.type() != null ? chunk.type() : "";
        String content = chunk.content() != null ? chunk.content() : "";
        boolean last = chunk.last();
        return switch (type) {
            case StreamEventType.FINAL, StreamEventType.AGENT_RESULT ->
                    List.of(new AgentEvent.TextMessageContent(messageId, content, last, chunk.tokenUsage()));
            case StreamEventType.REASONING_CHUNK, StreamEventType.REASONING, StreamEventType.POST_REASONING ->
                    List.of(new AgentEvent.ReasoningMessageContent(messageId, content, last));
            case StreamEventType.ERROR ->
                    List.of(new AgentEvent.RunError(content.isEmpty() ? "执行失败" : content, "EXECUTION_ERROR"));
            default -> List.of(new AgentEvent.Custom(type.isEmpty() ? "CHUNK" : type, content, last));
        };
    }
}
