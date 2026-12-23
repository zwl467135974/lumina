package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.SessionEventDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 会话事件 Mapper
 *
 * <p>写入发生在执行线程与 ForkJoinPool 公共池上（没有请求线程的租户上下文），写方法标注
 * {@code @InterceptorIgnore} 跳过租户插件、由 SQL 显式携带 tenant_id；读取在请求线程上，走租户插件。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface SessionEventMapper extends BaseMapper<SessionEventDO> {

    /**
     * 追加一批事件（同一 Run 内按 seq 升序；{@code (run_id, seq)} 唯一）
     *
     * @return 影响行数
     */
    @InterceptorIgnore(tenantLine = "true")
    @Insert("<script>" +
            "INSERT INTO lumina_session_event (tenant_id, turn_id, run_id, run_no, seq, event_type, message_id, " +
            "tool_call_id, model_visible, payload, agent_id, conversation_uuid, task_uuid, user_id) VALUES " +
            "<foreach collection='rows' item='r' separator=','>" +
            "(#{r.tenantId}, #{r.turnId}, #{r.runId}, #{r.runNo}, #{r.seq}, #{r.eventType}, #{r.messageId}, " +
            "#{r.toolCallId}, #{r.modelVisible}, #{r.payload}, #{r.agentId}, #{r.conversationUuid}, #{r.taskUuid}, #{r.userId})" +
            "</foreach>" +
            "</script>")
    int insertBatch(@Param("rows") List<SessionEventDO> rows);

    /** 分批删除保留期之前的事件行（按 create_time 索引） */
    @InterceptorIgnore(tenantLine = "true")
    @Delete("DELETE FROM lumina_session_event WHERE create_time < #{before} LIMIT #{limit}")
    int deleteOlderThan(@Param("before") LocalDateTime before, @Param("limit") int limit);
}
