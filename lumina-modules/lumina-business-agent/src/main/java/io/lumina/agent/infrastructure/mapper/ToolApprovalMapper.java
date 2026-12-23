package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.ToolApprovalDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 工具调用审批台账 Mapper
 *
 * <p>两个写入都发生在工具调用的等待线程上（创建时在审批端口、终态时在决定 / 超时结算），
 * 那里不一定有请求线程的租户上下文，所以标注 {@code @InterceptorIgnore} 跳过租户插件、
 * 由 SQL 显式携带 tenant_id（与 {@code AgentTaskMapper} 的后台写入同一做法）。
 * 读取（列表 / 详情）在请求线程上，走 BaseMapper + 租户插件。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface ToolApprovalMapper extends BaseMapper<ToolApprovalDO> {

    /**
     * 写入一条审批记录（创建时）
     *
     * @return 影响行数
     */
    @InterceptorIgnore(tenantLine = "true")
    @Insert("INSERT INTO lumina_tool_approval (approval_id, tenant_id, agent_id, trace_uuid, conversation_uuid, " +
            "requester_user_id, tool_name, category, reason, params_preview, status, expires_at) " +
            "VALUES (#{approvalId}, #{tenantId}, #{agentId}, #{traceUuid}, #{conversationUuid}, " +
            "#{requesterUserId}, #{toolName}, #{category}, #{reason}, #{paramsPreview}, #{status}, #{expiresAt})")
    int insertLedger(ToolApprovalDO row);

    /**
     * 写入终态（只对仍处于 PENDING 的记录生效：先到先得，与 Redis 的决定权抢占一致）
     *
     * @param status    终态（APPROVED / REJECTED / EXPIRED）
     * @param decidedBy 做出决定的用户，超时为空
     * @param decidedAt 决定时间
     * @return 影响行数
     */
    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE lumina_tool_approval SET status = #{status}, decided_by = #{decidedBy}, decided_at = #{decidedAt} " +
            "WHERE approval_id = #{approvalId} AND tenant_id = #{tenantId} AND status = 'PENDING'")
    int settleLedger(@Param("approvalId") String approvalId,
                     @Param("tenantId") Long tenantId,
                     @Param("status") String status,
                     @Param("decidedBy") Long decidedBy,
                     @Param("decidedAt") LocalDateTime decidedAt);

    /**
     * 续跑 / 结算时（C5）：把这次任务之前的 Run 里还挂着的 PENDING 审批标成 EXPIRED——等待它的进程已经不在了，
     * 不处理的话台账与通知里会一直显示"待审批"
     *
     * @param turnId   任务 UUID（Turn ID）
     * @param tenantId 租户
     * @param now      过期时间（记在 decided_at 上）
     * @return 影响行数
     */
    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE lumina_tool_approval a JOIN lumina_session_run r " +
            "ON r.run_id = a.trace_uuid AND r.tenant_id = a.tenant_id " +
            "SET a.status = 'EXPIRED', a.decided_at = #{now} " +
            "WHERE a.status = 'PENDING' AND a.tenant_id = #{tenantId} AND r.turn_id = #{turnId}")
    int expirePendingByTurn(@Param("turnId") String turnId, @Param("tenantId") Long tenantId,
                            @Param("now") LocalDateTime now);
}
