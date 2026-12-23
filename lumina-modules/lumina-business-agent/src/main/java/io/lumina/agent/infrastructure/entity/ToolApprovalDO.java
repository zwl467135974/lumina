package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 工具调用审批记录（台账，DO）
 *
 * <p>与 Redis 里的审批记录（{@code io.lumina.agent.domain.model.ToolApprovalRecord}）同一个 approvalId：
 * Redis 是等待期间的权威状态（终态后 60 秒消失），这张表是留痕——谁、在哪个 Agent 的哪次执行里、
 * 发起了什么工具调用、为什么需要审批、最后由谁在什么时候批准 / 拒绝 / 超时。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_tool_approval")
public class ToolApprovalDO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 审批 ID（与 Redis 记录同一个 ID） */
    @TableId(value = "approval_id", type = IdType.INPUT)
    private String approvalId;

    @TableField("tenant_id")
    private Long tenantId;

    @TableField("agent_id")
    private Long agentId;

    @TableField("trace_uuid")
    private String traceUuid;

    @TableField("conversation_uuid")
    private String conversationUuid;

    @TableField("requester_user_id")
    private Long requesterUserId;

    @TableField("tool_name")
    private String toolName;

    @TableField("category")
    private String category;

    @TableField("reason")
    private String reason;

    @TableField("params_preview")
    private String paramsPreview;

    /** PENDING / APPROVED / REJECTED / EXPIRED */
    @TableField("status")
    private String status;

    @TableField("expires_at")
    private LocalDateTime expiresAt;

    @TableField("decided_by")
    private Long decidedBy;

    @TableField("decided_at")
    private LocalDateTime decidedAt;

    @TableField(value = "create_time", fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField("update_time")
    private LocalDateTime updateTime;
}
