package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.AgentTraceDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Agent 推理链追踪 Mapper
 *
 * @author Lumina Team
 * @since 3.7.0
 */
@Mapper
public interface AgentTraceMapper extends BaseMapper<AgentTraceDO> {

    /**
     * 批量删除早于指定时间的 trace 记录（分批 LIMIT 避免大事务锁表）
     *
     * @param cutoff    截止时间（删除此时间之前的记录）
     * @param batchSize 每批删除上限
     * @return 实际删除的行数
     */
    @Delete("DELETE FROM lumina_agent_trace WHERE create_time < #{cutoff} LIMIT #{batchSize}")
    int deleteOlderThan(@Param("cutoff") LocalDateTime cutoff, @Param("batchSize") int batchSize);

    /**
     * 按 Trace UUID 更新（执行中的进度刷新与收尾）
     *
     * <p>落库在异步线程上执行，没有租户上下文；trace_uuid 全局唯一，按它定位。
     * instance_id 只在为空时补上（开始执行时写入的实例不会被后续刷新改掉）。
     *
     * @return 影响行数（0 = 这一行还没插入）
     */
    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE lumina_agent_trace SET agent_name = #{agentName}, agent_type = #{agentType}, " +
            "agent_id = #{agentId}, conversation_uuid = #{conversationUuid}, task_uuid = #{taskUuid}, " +
            "input_text = #{inputText}, output_text = #{outputText}, status = #{status}, " +
            "prompt_tokens = #{promptTokens}, completion_tokens = #{completionTokens}, total_tokens = #{totalTokens}, " +
            "duration_ms = #{durationMs}, started_at = #{startedAt}, finished_at = #{finishedAt}, steps = #{steps}, " +
            "instance_id = COALESCE(#{instanceId}, instance_id) " +
            "WHERE trace_uuid = #{traceUuid}")
    int updateByTraceUuid(AgentTraceDO row);

    /**
     * 执行中的推理链归属的实例集合（对账：逐实例判活）
     *
     * @since 3.15.0
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT DISTINCT instance_id FROM lumina_agent_trace " +
            "WHERE status = 'RUNNING' AND instance_id IS NOT NULL")
    List<String> selectRunningInstances();

    /**
     * 按实例把执行中的推理链标记为中断（心跳消失的死亡实例 / 本实例优雅停机）
     *
     * @since 3.15.0
     */
    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE lumina_agent_trace SET status = 'INTERRUPTED', output_text = #{message}, " +
            "finished_at = NOW(), duration_ms = TIMESTAMPDIFF(MICROSECOND, started_at, NOW()) DIV 1000 " +
            "WHERE status = 'RUNNING' AND instance_id = #{instanceId}")
    int markRunningInterruptedForInstance(@Param("instanceId") String instanceId,
                                          @Param("message") String message);

    /**
     * 标记无实例标识的"执行中"推理链（启动对账兜底：开始执行时没取到实例标识的行）
     *
     * @since 3.15.0
     */
    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE lumina_agent_trace SET status = 'INTERRUPTED', output_text = #{message}, " +
            "finished_at = NOW(), duration_ms = TIMESTAMPDIFF(MICROSECOND, started_at, NOW()) DIV 1000 " +
            "WHERE status = 'RUNNING' AND instance_id IS NULL")
    int markRunningInterruptedLegacyNull(@Param("message") String message);
}
