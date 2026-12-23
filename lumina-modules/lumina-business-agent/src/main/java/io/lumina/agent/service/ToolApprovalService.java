package io.lumina.agent.service;

import io.lumina.common.exception.BusinessException;

import java.util.List;

/**
 * 工具调用审批服务
 *
 * <p>授权规则（三条都要满足）：记录存在且待确认且未过期；记录的租户等于当前租户；
 * 当前用户能决定这条审批——规则见 {@link #canDecide}，决定端点与确认卡上的按钮共用它。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface ToolApprovalService {

    /** 审批权限码：拥有者可以审批他人的调用 */
    String APPROVAL_PERMISSION = "agent:tool-approval";

    /**
     * 当前用户能否决定这条审批
     *
     * <p>持有 {@link #APPROVAL_PERMISSION} 的人总能决定（租户管理员是被授权的审批方）。
     * 其余情况看有没有配置审批人名单：
     * <ul>
     *   <li>配置了名单（{@code approver-user-ids}）：只有名单里的人能决定。
     *       发起人不能批准自己的调用——配置审批人意味着职责分离</li>
     *   <li>没有配置名单：发起人自己确认</li>
     * </ul>
     *
     * @param requesterUserId         发起人用户 ID
     * @param approverUserIds         配置的审批人名单（可为 null）
     * @param userId                  当前用户 ID
     * @param holdsApprovalPermission 当前用户是否持有审批权限
     */
    static boolean canDecide(Long requesterUserId, List<Long> approverUserIds, Long userId,
                             boolean holdsApprovalPermission) {
        if (holdsApprovalPermission) {
            return true;
        }
        if (userId == null) {
            return false;
        }
        if (approverUserIds != null && !approverUserIds.isEmpty()) {
            return approverUserIds.contains(userId);
        }
        return userId.equals(requesterUserId);
    }

    /**
     * 处理一条待审批的工具调用
     *
     * @param approvalId 审批 ID
     * @param approved   true=本次放行（allow-once）；false=拒绝
     * @return true=本次决定生效；false=记录不存在、已处理或已过期
     * @throws BusinessException 记录的租户与当前租户不一致，或当前用户既非发起人也没有审批权限
     */
    boolean decide(String approvalId, boolean approved);

    /**
     * 等待方超时或等待被中断时，把记录结算为已超时
     *
     * @param approvalId 审批 ID
     * @return true=本次结算生效；false=已被决定或记录不存在
     */
    boolean settleExpired(String approvalId);

    /**
     * 分页查询本租户的审批记录（台账）
     *
     * @param status    状态过滤（PENDING / APPROVED / REJECTED / EXPIRED，可空）
     * @param toolName  工具名（可空）
     * @param agentId   Agent ID（可空）
     * @param traceUuid 所属执行 Trace UUID（可空）
     * @param startTime 发起时间下界（含，可空）
     * @param endTime   发起时间上界（不含，可空）
     * @param pageNum   页码
     * @param pageSize  每页数量
     */
    io.lumina.common.core.PageResult<io.lumina.agent.api.vo.ToolApprovalVO> listApprovals(
            String status, String toolName, Long agentId, String traceUuid,
            java.time.LocalDateTime startTime, java.time.LocalDateTime endTime,
            Integer pageNum, Integer pageSize);

    /**
     * 查询一条审批记录；不存在或跨租户返回 null
     */
    io.lumina.agent.api.vo.ToolApprovalVO getApproval(String approvalId);
}
