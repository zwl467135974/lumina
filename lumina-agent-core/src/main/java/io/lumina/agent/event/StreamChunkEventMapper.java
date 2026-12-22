package io.lumina.agent.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.agent.util.JsonUtils;

import java.util.List;

/**
 * 旧协议 StreamChunk → AgentEvent 适配
 *
 * <p>AG-UI 端点复用 {@code AgentService} 的完整执行管线（限流/预算/审计/记忆），
 * 拿到的是已投影的 {@code StreamChunk} 流；这里把 Lumina 自有的事件类型还原为
 * {@link AgentEvent}，再交给 {@link AgUiEventEncoder} 编码为 AG-UI 事件：
 * 正文增量与终态 → 文本消息内容，思考/行动过程 → 推理消息内容，工具调用生命周期按载荷里的
 * {@code toolCallId} 还原为 TOOL_CALL_START / ARGS / END / RESULT。未知类型归入 CUSTOM，不丢载荷。
 *
 * <p>AG-UI 没有工具结果增量事件：{@code TOOL_RESULT_CHUNK} 在此丢弃，完整结果随其后的
 * {@code TOOL_RESULT} 下发。
 *
 * <p>有状态：一次 run 使用一个实例（记录最近一次工具调用 ID，供缺少载荷的结果兜底）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class StreamChunkEventMapper {

    private final ObjectMapper objectMapper;

    /** 最近一次工具调用 ID */
    private String lastToolCallId;

    private int fallbackCallSeq;

    public StreamChunkEventMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper != null ? objectMapper : JsonUtils.OBJECT_MAPPER;
    }

    /**
     * 将 StreamChunk 映射为 AgentEvent
     *
     * @param chunk     旧协议分片
     * @param messageId 文本/推理消息的源 ID（由编码器映射为唯一输出 messageId）
     */
    public List<AgentEvent> fromChunk(StreamChunk chunk, String messageId) {
        if (chunk == null) {
            return List.of();
        }
        String type = chunk.type() != null ? chunk.type() : "";
        String content = chunk.content() != null ? chunk.content() : "";
        boolean last = chunk.last();
        return switch (type) {
            case StreamEventType.FINAL, StreamEventType.AGENT_RESULT ->
                    List.of(new AgentEvent.TextMessageContent(messageId, content, last, chunk.tokenUsage()));
            case StreamEventType.TEXT_CHUNK ->
                    List.of(new AgentEvent.TextMessageContent(messageId, content));
            case StreamEventType.REASONING_CHUNK, StreamEventType.REASONING, StreamEventType.POST_REASONING ->
                    List.of(new AgentEvent.ReasoningMessageContent(messageId, content, last));
            case StreamEventType.ACTING_CHUNK, StreamEventType.ACTING, StreamEventType.POST_ACTING ->
                    // 行动过程（如 Plan-Execute 的子任务进度）属于过程信息，按推理消息输出
                    List.of(new AgentEvent.ReasoningMessageContent(messageId, content, false));
            case StreamEventType.TOOL_CALL_START -> toolCallStart(content);
            case StreamEventType.TOOL_CALL_ARGS -> List.of(new AgentEvent.ToolCallArgs(
                    payloadToolCallId(content), payloadDelta(content)));
            case StreamEventType.TOOL_CALL_END -> List.of(new AgentEvent.ToolCallEnd(payloadToolCallId(content)));
            case StreamEventType.TOOL_RESULT -> List.of(new AgentEvent.ToolCallResult(
                    messageId, payloadToolCallId(content), payloadContent(content)));
            case StreamEventType.TOOL_RESULT_CHUNK -> List.of();
            case StreamEventType.ERROR ->
                    List.of(new AgentEvent.RunError(content.isEmpty() ? "执行失败" : content, "EXECUTION_ERROR"));
            default -> List.of(new AgentEvent.Custom(type.isEmpty() ? "CHUNK" : type, content, last));
        };
    }

    private List<AgentEvent> toolCallStart(String content) {
        ToolEventPayload payload = ToolEventPayload.parse(objectMapper, content);
        if (payload == null || payload.toolCallId() == null) {
            // 旧生产方只下发工具名：生成兜底调用 ID，后续 ARGS/END/RESULT 仍能串起来
            fallbackCallSeq++;
            lastToolCallId = "call-" + fallbackCallSeq;
            return List.of(new AgentEvent.ToolCallStart(lastToolCallId,
                    payload != null ? payload.toolCallName() : content));
        }
        lastToolCallId = payload.toolCallId();
        return List.of(new AgentEvent.ToolCallStart(payload.toolCallId(), payload.toolCallName()));
    }

    private String payloadToolCallId(String content) {
        ToolEventPayload payload = ToolEventPayload.parse(objectMapper, content);
        if (payload != null && payload.toolCallId() != null) {
            return payload.toolCallId();
        }
        if (lastToolCallId == null) {
            fallbackCallSeq++;
            lastToolCallId = "call-" + fallbackCallSeq;
        }
        return lastToolCallId;
    }

    private String payloadDelta(String content) {
        ToolEventPayload payload = ToolEventPayload.parse(objectMapper, content);
        return payload != null && payload.delta() != null ? payload.delta() : "";
    }

    private String payloadContent(String content) {
        ToolEventPayload payload = ToolEventPayload.parse(objectMapper, content);
        return payload != null ? payload.content() != null ? payload.content() : "" : content;
    }
}
