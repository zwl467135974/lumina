package io.lumina.agent.service.impl;

import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.domain.enums.ToolApprovalStatusEnum;
import io.lumina.agent.domain.model.ToolApprovalRecord;
import io.lumina.agent.service.ToolApprovalRegistry;
import io.lumina.agent.service.ToolApprovalService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Objects;

/**
 * 工具调用审批服务实现
 *
 * <p>决定流程：读记录 → 校验（待确认、未过期、同租户、有权决定）→
 * 抢占决定权 → 落终态 → 唤醒本实例等待方。抢占保证多实例、多人同时操作时
 * 只有一个决定生效；抢占失败一律返回 false，不覆盖已生效的决定。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ToolApprovalServiceImpl implements ToolApprovalService {

    private final ToolApprovalRegistry registry;

    /** 读取审批人名单（approver-user-ids）：配置后发起人不能自己批准自己的调用 */
    private final LuminaAgentProperties agentProperties;

    /** 审批台账（留痕 + 查询）。可选依赖——纯单元测试里没有这个 Bean，审批本身不依赖它 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.lumina.agent.service.ToolApprovalLedger approvalLedger;

    @Override
    public boolean decide(String approvalId, boolean approved) {
        ToolApprovalRecord record = registry.find(approvalId);
        if (record == null || !record.isPending()) {
            log.info("审批记录不存在或已处理: approvalId={}", approvalId);
            return false;
        }

        // 租户校验：只能处理本租户的审批
        Long tenantId = BaseContext.getTenantId();
        if (!Objects.equals(record.getTenantId(), tenantId)) {
            log.warn("工具审批被拒绝（跨租户）: approvalId={}, operator={}, operatorTenant={}, recordTenant={}",
                    approvalId, BaseContext.getUserId(), tenantId, record.getTenantId());
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }

        // 身份校验：发起人、审批人名单、审批权限——规则见 ToolApprovalService.canDecide
        Long userId = BaseContext.getUserId();
        boolean canDecide = ToolApprovalService.canDecide(record.getRequesterUserId(),
                agentProperties.getTool().getSecurity().getApproverUserIds(),
                userId, BaseContext.hasPermission(APPROVAL_PERMISSION));
        if (!canDecide) {
            log.warn("工具审批被拒绝（无权决定这条审批）: approvalId={}, operator={}, 发起人={}",
                    approvalId, userId, record.getRequesterUserId());
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }

        // 授权通过之后才处理过期：越权调用不能改动记录状态
        long now = System.currentTimeMillis();
        if (record.isExpired(now)) {
            log.info("审批已过期: approvalId={}, operator={}", approvalId, userId);
            settle(record, ToolApprovalStatusEnum.EXPIRED, null, now);
            return false;
        }

        if (!settle(record, approved ? ToolApprovalStatusEnum.APPROVED : ToolApprovalStatusEnum.REJECTED,
                userId, now)) {
            log.info("审批已被他人处理: approvalId={}, operator={}", approvalId, userId);
            return false;
        }
        log.info("审批已处理: approvalId={}, approved={}, operator={}, 发起人={}, 等待={}ms",
                approvalId, approved, userId, record.getRequesterUserId(),
                now - nullToZero(record.getCreatedAt()));
        return true;
    }

    @Override
    public boolean settleExpired(String approvalId) {
        ToolApprovalRecord record = registry.find(approvalId);
        if (record == null || !record.isPending()) {
            return false;
        }
        boolean settled = settle(record, ToolApprovalStatusEnum.EXPIRED, null, System.currentTimeMillis());
        log.info("审批结算为已超时: approvalId={}, 生效={}", approvalId, settled);
        return settled;
    }

    /**
     * 写入终态：先抢决定权（只允许一方生效），再落记录、唤醒本实例等待方
     *
     * @return true=本次终态生效；false=已被他人决定或写入失败
     */
    private boolean settle(ToolApprovalRecord record, ToolApprovalStatusEnum status,
                           Long decidedBy, long now) {
        String approvalId = record.getApprovalId();
        Duration ttl = ToolApprovalRegistry.ttlUntil(nullToZero(record.getExpiresAt()), now);
        if (!registry.claim(approvalId, ttl)) {
            return false;
        }
        record.settle(status, decidedBy, now);
        if (!registry.update(record, ttl)) {
            log.error("审批终态写入失败（本次决定按未生效处理）: approvalId={}, status={}", approvalId, status);
            return false;
        }
        registry.wake(approvalId, status == ToolApprovalStatusEnum.APPROVED);
        if (approvalLedger != null) {
            approvalLedger.settled(record);
        }
        return true;
    }

    @Override
    public io.lumina.common.core.PageResult<io.lumina.agent.api.vo.ToolApprovalVO> listApprovals(
            String status, String toolName, Long agentId, String traceUuid,
            java.time.LocalDateTime startTime, java.time.LocalDateTime endTime,
            Integer pageNum, Integer pageSize) {
        if (approvalLedger == null) {
            throw new IllegalStateException("审批台账未装配");
        }
        return approvalLedger.page(status, toolName, agentId, traceUuid, startTime, endTime, pageNum, pageSize);
    }

    @Override
    public io.lumina.agent.api.vo.ToolApprovalVO getApproval(String approvalId) {
        if (approvalLedger == null) {
            throw new IllegalStateException("审批台账未装配");
        }
        return approvalLedger.find(approvalId);
    }

    private static long nullToZero(Long value) {
        return value != null ? value : 0L;
    }
}
