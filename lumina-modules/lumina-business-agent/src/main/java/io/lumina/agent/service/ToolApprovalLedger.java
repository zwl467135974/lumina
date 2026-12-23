package io.lumina.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.lumina.agent.api.vo.ToolApprovalVO;
import io.lumina.agent.domain.enums.ToolApprovalStatusEnum;
import io.lumina.agent.domain.model.ToolApprovalRecord;
import io.lumina.agent.infrastructure.entity.ToolApprovalDO;
import io.lumina.agent.infrastructure.mapper.ToolApprovalMapper;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.PageResult;
import io.lumina.framework.audit.event.AuditEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 工具审批台账：审批记录的持久化留痕 + 生命周期审计
 *
 * <p>Redis 里的审批记录是等待期间的权威状态，终态后一分钟就消失；台账把每一条审批
 * （发起、原因、参数预览、截止时间、最终由谁在何时批准 / 拒绝 / 超时）留下来，供审计面回看。
 * 写入失败只记日志，不影响审批本身——审批的权威状态在 Redis，台账是留痕。
 *
 * <p>审计：发起时记 {@code tool_approval / CREATE}；超时结算记 {@code tool_approval / UPDATE}
 * （人工批准 / 拒绝已由决定端点的 {@code @Audit} 记录，这里不重复）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ToolApprovalLedger {

    /** 审计模块 */
    static final String AUDIT_MODULE = "tool_approval";

    /** reason / params_preview 列上限 */
    static final int TEXT_MAX = 500;

    private final ToolApprovalMapper approvalMapper;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * 审批已发起：写台账 + 审计
     */
    public void created(ToolApprovalRecord record) {
        if (record == null || record.getApprovalId() == null) {
            return;
        }
        try {
            approvalMapper.insertLedger(toRow(record));
        } catch (Exception e) {
            log.warn("审批台账写入失败（不影响审批）: approvalId={}, error={}", record.getApprovalId(), e.getMessage());
        }
        publishAudit(record, "CREATE", "工具调用等待审批：" + record.getToolName(), record.getRequesterUserId());
    }

    /**
     * 审批落终态：更新台账；超时结算另记审计（无人决定，没有端点审计可依赖）
     *
     * <p>超时审计归到发起这次调用的用户：没有人做出决定，事件说的是"谁的调用超时了"。
     */
    public void settled(ToolApprovalRecord record) {
        if (record == null || record.getApprovalId() == null || record.getStatus() == null) {
            return;
        }
        try {
            approvalMapper.settleLedger(record.getApprovalId(), record.getTenantId(), record.getStatus(),
                    record.getDecidedBy(), toLocalDateTime(record.getDecidedAt()));
        } catch (Exception e) {
            log.warn("审批台账更新失败（不影响审批）: approvalId={}, status={}, error={}",
                    record.getApprovalId(), record.getStatus(), e.getMessage());
        }
        if (ToolApprovalStatusEnum.EXPIRED.name().equals(record.getStatus())) {
            publishAudit(record, "UPDATE", "工具调用审批超时（按拒绝处理）：" + record.getToolName(),
                    record.getRequesterUserId());
        }
    }

    /**
     * 分页查询本租户的审批记录（请求线程：租户条件显式带上，不依赖插件）
     */
    public PageResult<ToolApprovalVO> page(String status, String toolName, Long agentId, String traceUuid,
                                           LocalDateTime startTime, LocalDateTime endTime,
                                           Integer pageNum, Integer pageSize) {
        LambdaQueryWrapper<ToolApprovalDO> wrapper = new LambdaQueryWrapper<ToolApprovalDO>()
                .eq(ToolApprovalDO::getTenantId, currentTenantId())
                .orderByDesc(ToolApprovalDO::getCreateTime);
        if (status != null && !status.isBlank()) {
            wrapper.eq(ToolApprovalDO::getStatus, status.toUpperCase());
        }
        if (toolName != null && !toolName.isBlank()) {
            wrapper.eq(ToolApprovalDO::getToolName, toolName);
        }
        if (agentId != null) {
            wrapper.eq(ToolApprovalDO::getAgentId, agentId);
        }
        if (traceUuid != null && !traceUuid.isBlank()) {
            wrapper.eq(ToolApprovalDO::getTraceUuid, traceUuid);
        }
        if (startTime != null) {
            wrapper.ge(ToolApprovalDO::getCreateTime, startTime);
        }
        if (endTime != null) {
            wrapper.lt(ToolApprovalDO::getCreateTime, endTime);
        }
        Page<ToolApprovalDO> page = approvalMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        return PageResult.of(page.getRecords().stream().map(ToolApprovalLedger::toVO).toList(),
                page.getTotal(), pageNum, pageSize);
    }

    /**
     * 查询一条审批记录；不存在或跨租户统一返回 null（不泄露存在性）
     */
    public ToolApprovalVO find(String approvalId) {
        if (approvalId == null || approvalId.isBlank()) {
            return null;
        }
        ToolApprovalDO row = approvalMapper.selectOne(new LambdaQueryWrapper<ToolApprovalDO>()
                .eq(ToolApprovalDO::getApprovalId, approvalId)
                .eq(ToolApprovalDO::getTenantId, currentTenantId()));
        return row != null ? toVO(row) : null;
    }

    private static ToolApprovalDO toRow(ToolApprovalRecord record) {
        ToolApprovalDO row = new ToolApprovalDO();
        row.setApprovalId(record.getApprovalId());
        row.setTenantId(record.getTenantId() != null ? record.getTenantId() : 0L);
        row.setAgentId(record.getAgentId());
        row.setTraceUuid(record.getTraceUuid());
        row.setConversationUuid(record.getConversationId());
        row.setRequesterUserId(record.getRequesterUserId());
        row.setToolName(record.getToolName());
        row.setCategory(record.getCategory());
        row.setReason(truncate(record.getReason()));
        row.setParamsPreview(truncate(record.getParamsPreview()));
        row.setStatus(record.getStatus());
        row.setExpiresAt(toLocalDateTime(record.getExpiresAt()));
        return row;
    }

    private static ToolApprovalVO toVO(ToolApprovalDO row) {
        ToolApprovalVO vo = new ToolApprovalVO();
        vo.setApprovalId(row.getApprovalId());
        vo.setAgentId(row.getAgentId());
        vo.setTraceUuid(row.getTraceUuid());
        vo.setConversationUuid(row.getConversationUuid());
        vo.setRequesterUserId(row.getRequesterUserId());
        vo.setToolName(row.getToolName());
        vo.setCategory(row.getCategory());
        vo.setReason(row.getReason());
        vo.setParamsPreview(row.getParamsPreview());
        vo.setStatus(row.getStatus());
        vo.setExpiresAt(row.getExpiresAt());
        vo.setDecidedBy(row.getDecidedBy());
        vo.setDecidedAt(row.getDecidedAt());
        vo.setCreateTime(row.getCreateTime());
        return vo;
    }

    /** 审计失败只记日志，不影响审批 */
    private void publishAudit(ToolApprovalRecord record, String action, String description, Long userId) {
        try {
            eventPublisher.publishEvent(AuditEvent.builder()
                    .module(AUDIT_MODULE)
                    .action(action)
                    .description(description)
                    .targetType("ToolApproval")
                    .targetId(record.getApprovalId())
                    .success(true)
                    .durationMs(0L)
                    .tenantId(record.getTenantId())
                    .userId(userId)
                    .agentId(record.getAgentId())
                    .traceUuid(record.getTraceUuid())
                    .conversationUuid(record.getConversationId())
                    .requestMethod("ENGINE")
                    .build());
        } catch (Exception e) {
            log.warn("审批审计事件发布失败（不影响审批）: approvalId={}, error={}", record.getApprovalId(), e.getMessage());
        }
    }

    private static LocalDateTime toLocalDateTime(Long epochMilli) {
        return epochMilli != null
                ? LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMilli), ZoneId.systemDefault())
                : null;
    }

    private static String truncate(String text) {
        if (text == null || text.length() <= TEXT_MAX) {
            return text;
        }
        return text.substring(0, TEXT_MAX - 1) + "…";
    }

    private static Long currentTenantId() {
        Long tenantId = BaseContext.getTenantId();
        return tenantId != null ? tenantId : 0L;
    }
}
