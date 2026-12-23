package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 策略扣留复核台账 DO（D6 suppressOutput）：被扣留的完整响应待复核
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_policy_withheld")
public class PolicyWithheldDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;
    /** 复核单号（占位文本里给调用方的那个） */
    private String reviewId;
    private Long agentId;
    private String conversationUuid;
    private Long userId;
    private String traceUuid;
    private Long ruleId;
    private String ruleName;
    private String reason;
    /** 被扣留的完整响应原文（复核用） */
    private String content;
    /** PENDING / APPROVED / REJECTED */
    private String status;
    private Long reviewerId;
    private String reviewComment;
    private LocalDateTime decidedAt;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
