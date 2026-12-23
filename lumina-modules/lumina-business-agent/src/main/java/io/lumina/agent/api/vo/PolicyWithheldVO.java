package io.lumina.agent.api.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 扣留复核台账 VO（D6 suppressOutput）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class PolicyWithheldVO {

    private String reviewId;
    private Long agentId;
    private String conversationUuid;
    private Long userId;
    private String traceUuid;
    private Long ruleId;
    private String ruleName;
    private String reason;
    /** PENDING / APPROVED / REJECTED */
    private String status;
    private Long reviewerId;
    private String reviewComment;
    private LocalDateTime decidedAt;
    private LocalDateTime createTime;
    /** 列表里的短预览（前 120 字符） */
    private String contentPreview;
    /** 完整原文：详情（复核权限）/ 属主在复核通过后取回时才有 */
    private String content;
}
