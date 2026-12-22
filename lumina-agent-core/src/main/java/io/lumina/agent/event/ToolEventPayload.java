package io.lumina.agent.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 旧协议工具事件载荷（{@code TOOL_CALL_START/ARGS/END}、{@code TOOL_RESULT}、{@code TOOL_RESULT_CHUNK}
 * 分片的 content）
 *
 * <p>工具调用生命周期需要 {@code toolCallId} 把开始、参数、结束、结果串起来，纯文本装不下；
 * 与 {@code TOOL_APPROVAL_*} 一样采用 JSON 载荷。写入方（{@link StreamChunkProjector}）与读取方
 * （{@link StreamChunkEventMapper}）共用同一组字段名。
 *
 * @param toolCallId    工具调用 ID
 * @param toolCallName  工具名（START / RESULT / RESULT_CHUNK 携带）
 * @param delta         参数增量（ARGS）或结果增量（RESULT_CHUNK）
 * @param content       结果全文（RESULT）
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ToolEventPayload(String toolCallId, String toolCallName, String delta, String content) {

    public static final String TOOL_CALL_ID = "toolCallId";
    public static final String TOOL_CALL_NAME = "toolCallName";
    public static final String DELTA = "delta";
    public static final String CONTENT = "content";

    /**
     * 序列化为旧协议分片的 content
     */
    public String toJson() {
        try {
            return mapper().writeValueAsString(this);
        } catch (Exception e) {
            throw new IllegalStateException("工具事件载荷序列化失败", e);
        }
    }

    /**
     * 从旧协议分片的 content 解析；不是 JSON 对象时返回 null（调用方按纯文本兜底）
     */
    public static ToolEventPayload parse(ObjectMapper objectMapper, String json) {
        if (json == null || json.isBlank() || json.trim().charAt(0) != '{') {
            return null;
        }
        try {
            return (objectMapper != null ? objectMapper : mapper()).readValue(json, ToolEventPayload.class);
        } catch (Exception e) {
            return null;
        }
    }

    private static ObjectMapper mapper() {
        return io.lumina.agent.util.JsonUtils.OBJECT_MAPPER;
    }
}
