package io.lumina.agent.api.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工具审批记录 VO（台账）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class ToolApprovalVO {

    /** 审批 ID */
    private String approvalId;

    /** 发起调用的 Agent ID */
    private Long agentId;

    /** 所属执行 Trace UUID */
    private String traceUuid;

    /** 会话 UUID（非会话入口为空） */
    private String conversationUuid;

    /** 发起调用的用户 */
    private Long requesterUserId;

    /** 工具名 */
    private String toolName;

    /** 工具分类 */
    private String category;

    /** 拦截器给出的审批原因 */
    private String reason;

    /** 参数预览（已脱敏、已截断） */
    private String paramsPreview;

    /** PENDING / APPROVED / REJECTED / EXPIRED */
    private String status;

    /** 截止时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private LocalDateTime expiresAt;

    /** 做出决定的用户（超时为空） */
    private Long decidedBy;

    /** 决定时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private LocalDateTime decidedAt;

    /** 发起时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss", timezone = "GMT+8")
    private LocalDateTime createTime;
}
