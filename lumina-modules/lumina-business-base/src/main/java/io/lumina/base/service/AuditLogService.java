package io.lumina.base.service;

import io.lumina.base.api.dto.audit.AuditLogQuery;
import io.lumina.base.infrastructure.entity.AuditLogDO;
import io.lumina.common.core.PageResult;

import java.util.List;
import java.util.function.Consumer;

/**
 * 审计日志业务服务
 *
 * @author Lumina Team
 * @since 1.1.0
 */
public interface AuditLogService {

    /** 导出时每批读取的行数 */
    int EXPORT_BATCH_SIZE = 500;

    /**
     * 分页查询审计日志
     *
     * @param module   业务模块（可选）
     * @param action   操作类型（可选）
     * @param userId   操作人 ID（可选）
     * @param pageNum  页码
     * @param pageSize 每页数量
     * @return 分页结果
     */
    PageResult<AuditLogDO> listAuditLogs(String module, String action, Long userId, Integer pageNum, Integer pageSize);

    /**
     * 分页查询审计日志（支持按 Agent 归因过滤）
     *
     * @param module   业务模块（可选）
     * @param action   操作类型（可选）
     * @param userId   操作人 ID（可选）
     * @param agentId  Agent ID（可选，D5 按 Agent 归因）
     * @param pageNum  页码
     * @param pageSize 每页数量
     */
    default PageResult<AuditLogDO> listAuditLogs(String module, String action, Long userId, Long agentId,
                                                 Integer pageNum, Integer pageSize) {
        return listAuditLogs(module, action, userId, pageNum, pageSize);
    }

    /**
     * 按完整条件分页查询（列表端点）
     */
    PageResult<AuditLogDO> listAuditLogs(AuditLogQuery query);

    /**
     * 按条件计数（导出前判断是否超过行数上限）
     */
    long countAuditLogs(AuditLogQuery query);

    /**
     * 按条件流式导出：按键集分页（audit_id 倒序）逐批读取，每批交给消费者；
     * 读到上限或没有更多行即停。导出期间新写入的行不影响已读范围。
     *
     * @param query    查询条件
     * @param maxRows  最多读取的行数
     * @param consumer 每批行（按 audit_id 倒序）
     * @return 实际读取的行数
     */
    long exportAuditLogs(AuditLogQuery query, long maxRows, Consumer<List<AuditLogDO>> consumer);
}
