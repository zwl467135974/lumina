package io.lumina.agent.domain.model;

import io.lumina.agent.domain.enums.ToolApprovalStatusEnum;
import lombok.Data;

/**
 * 工具调用审批记录（一次待确认的工具调用）
 *
 * <p>存放于 Redis（存活时间 = 审批超时 + 保留时长），多实例都读得到。
 * 状态只在 PENDING → APPROVED / REJECTED / EXPIRED 之间单向流转；
 * 终态是否生效由审批登记表用原子抢占保证，本对象只负责状态规则。
 *
 * <p>时间字段使用 epoch 毫秒、状态使用枚举名，不依赖存储层编解码对特殊类型的处理。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class ToolApprovalRecord {

    /** 审批 ID */
    private String approvalId;

    /** 记录所属租户 */
    private Long tenantId;

    /** 发起调用的用户 */
    private Long requesterUserId;

    /** 会话 ID（非会话入口为空） */
    private String conversationId;

    /** 发起调用的 Agent ID（可空） */
    private Long agentId;

    /** 所属执行 Trace UUID（台账与审计据此关联到这次执行，可空） */
    private String traceUuid;

    /** 工具名 */
    private String toolName;

    /** 工具分类 */
    private String category;

    /** 拦截器给出的审批原因 */
    private String reason;

    /** 参数预览（已脱敏、已截断） */
    private String paramsPreview;

    /** 状态（{@link ToolApprovalStatusEnum} 的名称） */
    private String status;

    /** 发起时间（epoch 毫秒） */
    private Long createdAt;

    /** 截止时间（epoch 毫秒），超过即不可再决定 */
    private Long expiresAt;

    /** 做出决定的用户（超时为空） */
    private Long decidedBy;

    /** 决定时间（epoch 毫秒） */
    private Long decidedAt;

    /**
     * 是否仍待确认
     */
    public boolean isPending() {
        return ToolApprovalStatusEnum.PENDING.name().equals(status);
    }

    /**
     * 是否已过截止时间
     */
    public boolean isExpired(long now) {
        return expiresAt != null && now >= expiresAt;
    }

    /**
     * 判定为终态
     *
     * @param status    终态（APPROVED / REJECTED / EXPIRED）
     * @param decidedBy 做出决定的用户，超时为空
     * @param now       当前时间（epoch 毫秒）
     */
    public void settle(ToolApprovalStatusEnum status, Long decidedBy, long now) {
        this.status = status.name();
        this.decidedBy = decidedBy;
        this.decidedAt = now;
    }
}
