package io.lumina.base.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.lumina.base.api.dto.audit.AuditLogQuery;
import io.lumina.base.infrastructure.entity.AuditLogDO;
import io.lumina.base.infrastructure.mapper.AuditLogMapper;
import io.lumina.base.service.AuditLogService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.PageResult;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.audit.AuditModules;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Consumer;

/**
 * 审计日志业务服务实现
 *
 * <p>{@code lumina_audit_log} 在租户插件的 ALWAYS_IGNORE 列表里，所有查询（含导出）都在这里
 * 手动追加租户条件——漏一处就是跨租户泄露。
 *
 * @author Lumina Team
 * @since 1.1.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuditLogServiceImpl implements AuditLogService {

    private final AuditLogMapper auditLogMapper;

    @Override
    public PageResult<AuditLogDO> listAuditLogs(String module, String action, Long userId,
                                                Integer pageNum, Integer pageSize) {
        return listAuditLogs(module, action, userId, null, pageNum, pageSize);
    }

    @Override
    public PageResult<AuditLogDO> listAuditLogs(String module, String action, Long userId, Long agentId,
                                                Integer pageNum, Integer pageSize) {
        AuditLogQuery query = new AuditLogQuery();
        query.setModule(module);
        query.setAction(action);
        query.setUserId(userId);
        query.setAgentId(agentId);
        query.setPageNum(pageNum);
        query.setPageSize(pageSize);
        return listAuditLogs(query);
    }

    @Override
    public PageResult<AuditLogDO> listAuditLogs(AuditLogQuery query) {
        validateRange(query);
        LambdaQueryWrapper<AuditLogDO> wrapper = buildWrapper(query);
        // create_time 只到秒，同一秒内多条很常见：再按 audit_id 倒序保证分页稳定
        wrapper.orderByDesc(AuditLogDO::getCreateTime)
                .orderByDesc(AuditLogDO::getAuditId);

        Page<AuditLogDO> page = new Page<>(query.getPageNum(), query.getPageSize());
        Page<AuditLogDO> result = auditLogMapper.selectPage(page, wrapper);

        return PageResult.of(result.getRecords(), result.getTotal(), query.getPageNum(), query.getPageSize());
    }

    @Override
    public long countAuditLogs(AuditLogQuery query) {
        validateRange(query);
        Long total = auditLogMapper.selectCount(buildWrapper(query));
        return total != null ? total : 0L;
    }

    @Override
    public long exportAuditLogs(AuditLogQuery query, long maxRows, Consumer<List<AuditLogDO>> consumer) {
        validateRange(query);
        long exported = 0;
        long lastId = Long.MAX_VALUE;
        while (exported < maxRows) {
            int limit = (int) Math.min(EXPORT_BATCH_SIZE, maxRows - exported);
            LambdaQueryWrapper<AuditLogDO> wrapper = buildWrapper(query);
            // 键集分页：以自增主键为游标，导出期间新写入的行不会挤进已读范围，也不会因 offset 漂移而重复
            if (lastId != Long.MAX_VALUE) {
                wrapper.lt(AuditLogDO::getAuditId, lastId);
            }
            wrapper.orderByDesc(AuditLogDO::getAuditId)
                    .last("LIMIT " + limit);
            List<AuditLogDO> rows = auditLogMapper.selectList(wrapper);
            if (rows.isEmpty()) {
                break;
            }
            consumer.accept(rows);
            exported += rows.size();
            lastId = rows.get(rows.size() - 1).getAuditId();
            if (rows.size() < limit) {
                break;
            }
        }
        return exported;
    }

    private LambdaQueryWrapper<AuditLogDO> buildWrapper(AuditLogQuery query) {
        LambdaQueryWrapper<AuditLogDO> wrapper = new LambdaQueryWrapper<>();
        // lumina_audit_log 在租户插件 ALWAYS_IGNORE 列表中，需手动追加租户过滤
        Long tenantId = BaseContext.getTenantId();
        wrapper.eq(AuditLogDO::getTenantId, tenantId != null ? tenantId : 0L);
        if (StringUtils.hasText(query.getModule())) {
            wrapper.eq(AuditLogDO::getModule, query.getModule());
        }
        if (query.getModules() != null && !query.getModules().isEmpty()) {
            wrapper.in(AuditLogDO::getModule, query.getModules());
        }
        if (Boolean.TRUE.equals(query.getAiEvent())) {
            wrapper.in(AuditLogDO::getModule, AuditModules.AI_EVENT_CODES);
        }
        if (StringUtils.hasText(query.getAction())) {
            wrapper.eq(AuditLogDO::getAction, query.getAction());
        }
        if (query.getUserId() != null) {
            wrapper.eq(AuditLogDO::getUserId, query.getUserId());
        }
        if (StringUtils.hasText(query.getUsername())) {
            wrapper.eq(AuditLogDO::getUsername, query.getUsername());
        }
        if (query.getAgentId() != null) {
            wrapper.eq(AuditLogDO::getAgentId, query.getAgentId());
        }
        if (query.getStatus() != null) {
            wrapper.eq(AuditLogDO::getStatus, query.getStatus());
        }
        LocalDateTime start = query.getStartTime();
        LocalDateTime end = query.getEndTime();
        if (start != null) {
            wrapper.ge(AuditLogDO::getCreateTime, start);
        }
        if (end != null) {
            wrapper.lt(AuditLogDO::getCreateTime, end);
        }
        if (StringUtils.hasText(query.getTraceUuid())) {
            wrapper.eq(AuditLogDO::getTraceUuid, query.getTraceUuid());
        }
        if (StringUtils.hasText(query.getConversationUuid())) {
            wrapper.eq(AuditLogDO::getConversationUuid, query.getConversationUuid());
        }
        return wrapper;
    }

    private void validateRange(AuditLogQuery query) {
        if (query.getStartTime() != null && query.getEndTime() != null
                && !query.getEndTime().isAfter(query.getStartTime())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "结束时间必须晚于开始时间");
        }
    }
}
