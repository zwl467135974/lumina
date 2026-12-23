package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.SessionRunDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 会话执行 Run Mapper
 *
 * <p>写入发生在执行线程与 ForkJoinPool 公共池上（没有请求线程的租户上下文），写方法标注
 * {@code @InterceptorIgnore} 跳过租户插件、由 SQL 显式携带 tenant_id；读取在请求线程上，走租户插件。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface SessionRunMapper extends BaseMapper<SessionRunDO> {

    /**
     * 开一个 Run：{@code (turn_id, run_no)} 唯一，{@code run_id} 唯一——冲突时抛 DuplicateKeyException
     *
     * @return 影响行数
     */
    @InterceptorIgnore(tenantLine = "true")
    @Insert("INSERT INTO lumina_session_run (tenant_id, turn_id, run_id, run_no, agent_id, agent_name, agent_type, " +
            "conversation_uuid, task_uuid, user_id, kind, resumed_from_run_id, resumed_by, status, incomplete) " +
            "VALUES (#{tenantId}, #{turnId}, #{runId}, #{runNo}, #{agentId}, #{agentName}, #{agentType}, " +
            "#{conversationUuid}, #{taskUuid}, #{userId}, #{kind}, #{resumedFromRunId}, #{resumedBy}, " +
            "#{status}, #{incomplete})")
    int insertRun(SessionRunDO row);

    /** 某个 Turn 已用的最大 Run 序号（没有则为 0） */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT COALESCE(MAX(run_no), 0) FROM lumina_session_run WHERE turn_id = #{turnId} AND tenant_id = #{tenantId}")
    int selectMaxRunNo(@Param("turnId") String turnId, @Param("tenantId") Long tenantId);

    /**
     * Run 结束：写终态（只对仍在 RUNNING 的行生效）
     *
     * @return 影响行数
     */
    @InterceptorIgnore(tenantLine = "true")
    @Update("UPDATE lumina_session_run SET status = #{status}, incomplete = #{incomplete}, finish_time = NOW(3) " +
            "WHERE run_id = #{runId} AND tenant_id = #{tenantId} AND status = 'RUNNING'")
    int finishRun(@Param("runId") String runId, @Param("tenantId") Long tenantId,
                  @Param("status") String status, @Param("incomplete") int incomplete);

    /** 分批删除保留期之前的 Run 行 */
    @InterceptorIgnore(tenantLine = "true")
    @Delete("DELETE FROM lumina_session_run WHERE create_time < #{before} LIMIT #{limit}")
    int deleteOlderThan(@Param("before") LocalDateTime before, @Param("limit") int limit);
}
