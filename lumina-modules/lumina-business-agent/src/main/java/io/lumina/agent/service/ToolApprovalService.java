package io.lumina.agent.service;

import io.lumina.common.exception.BusinessException;

/**
 * 工具调用审批服务
 *
 * <p>授权规则（三条都要满足）：记录存在且待确认且未过期；记录的租户等于当前租户；
 * 当前用户是发起人，或拥有 {@link #APPROVAL_PERMISSION}。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface ToolApprovalService {

    /** 审批权限码：拥有者可以审批他人的调用 */
    String APPROVAL_PERMISSION = "agent:tool-approval";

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
}
