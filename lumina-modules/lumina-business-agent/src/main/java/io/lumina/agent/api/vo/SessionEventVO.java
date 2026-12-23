package io.lumina.agent.api.vo;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 会话事件（VO）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class SessionEventVO {
    /** Run 内的事件序号，从 1 起连续 */
    private Integer seq;
    private String runId;
    private Integer runNo;
    /** 事件类型：RUN_STARTED / RUN_RESUMED / MODEL_INPUT / MODEL_CALL_FINISHED / TOOL_CALL_STARTED /
     * TOOL_CALL_FINISHED / TOOL_CALL_FAILED / CHECKPOINT / POLICY_ACTION / RUN_FINISHED */
    private String eventType;
    private String messageId;
    private String toolCallId;
    /** 内容是否进入过模型可见上下文 */
    private Boolean modelVisible;
    private LocalDateTime createTime;
    /** 事件载荷（结构随事件类型不同；超过存储上限时只有 truncated=true 与原因） */
    private JsonNode payload;
}
