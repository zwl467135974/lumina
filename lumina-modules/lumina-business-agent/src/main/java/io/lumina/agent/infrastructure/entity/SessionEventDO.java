package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 会话事件（DO）：append-only 日志的一行
 *
 * <p>seq 在 Run 内从 1 起连续（1 恒为 RUN_STARTED / RUN_RESUMED）。只追加、不更新。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_session_event")
public class SessionEventDO implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("turn_id")
    private String turnId;

    @TableField("run_id")
    private String runId;

    @TableField("run_no")
    private Integer runNo;

    @TableField("seq")
    private Integer seq;

    @TableField("event_type")
    private String eventType;

    @TableField("message_id")
    private String messageId;

    @TableField("tool_call_id")
    private String toolCallId;

    @TableField("model_visible")
    private Integer modelVisible;

    /** JSON 文本（MySQL JSON 列） */
    @TableField("payload")
    private String payload;

    @TableField("agent_id")
    private Long agentId;

    @TableField("conversation_uuid")
    private String conversationUuid;

    @TableField("task_uuid")
    private String taskUuid;

    @TableField("user_id")
    private Long userId;

    @TableField("create_time")
    private LocalDateTime createTime;
}
