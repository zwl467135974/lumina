package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.api.vo.CostSpanGroupVO;
import io.lumina.agent.infrastructure.entity.CostSpanDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 成本账本 Mapper（聚合统计走 @Select，条件 CRUD 由 BaseMapper 提供）
 *
 * <p>聚合只用到 COUNT / SUM / MAX，不依赖数据库方言函数：按天汇总靠写入时在 Java 侧取好的
 * {@code cost_date} 列，不在 SQL 里截取日期；派生指标（占比、失败数）在 Service 里算。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface CostSpanMapper extends BaseMapper<CostSpanDO> {

    /** 分组维度 → SELECT 里的维度列（与 {@link #DIMENSION_GROUP_BY} 一一对应） */
    String DIMENSION_SELECT = "<choose>"
            + "<when test=\"dimension == 'agent'\">agent_id AS agentId, agent_name AS agentName, </when>"
            + "<when test=\"dimension == 'conversation'\">conversation_uuid AS conversationUuid, </when>"
            + "<when test=\"dimension == 'subAgent'\">agent_id AS agentId, agent_name AS agentName, caller_name AS callerName, </when>"
            + "<when test=\"dimension == 'tool'\">tool_name AS toolName, </when>"
            + "<when test=\"dimension == 'model'\">provider, model_name AS modelName, </when>"
            + "<otherwise>caller_type AS callerType, </otherwise>"
            + "</choose>";

    /** 分组维度 → GROUP BY 里的维度列 */
    String DIMENSION_GROUP_BY = "<choose>"
            + "<when test=\"dimension == 'agent'\">agent_id, agent_name, </when>"
            + "<when test=\"dimension == 'conversation'\">conversation_uuid, </when>"
            + "<when test=\"dimension == 'subAgent'\">agent_id, agent_name, caller_name, </when>"
            + "<when test=\"dimension == 'tool'\">tool_name, </when>"
            + "<when test=\"dimension == 'model'\">provider, model_name, </when>"
            + "<otherwise>caller_type, </otherwise>"
            + "</choose>";

    /**
     * 按一个维度分组聚合（外加发生日期与计价来源）
     *
     * @param tenantId  租户
     * @param from      起始日期（含）
     * @param to        结束日期（含）
     * @param dimension agent / conversation / subAgent / tool / model / 其它值按执行者类型
     * @param spanType  MODEL / TOOL；为空不限
     */
    @Select("<script>"
            + "SELECT cost_date AS costDate, " + DIMENSION_SELECT
            + "pricing_source AS pricingSource, "
            + "COUNT(*) AS calls, "
            + "SUM(input_tokens) AS inputTokens, SUM(cached_tokens) AS cachedTokens, SUM(output_tokens) AS outputTokens, "
            + "SUM(success) AS successCalls, SUM(duration_ms) AS durationMs, "
            + "SUM(input_chars) AS inputChars, SUM(result_chars) AS resultChars, SUM(est_tokens) AS estTokens, "
            + "SUM(cost) AS cost, MAX(create_time) AS lastActiveAt "
            + "FROM lumina_cost_span "
            + "WHERE tenant_id = #{tenantId} AND cost_date &gt;= #{from} AND cost_date &lt;= #{to} "
            + "<if test=\"spanType != null\">AND span_type = #{spanType} </if>"
            // 主 Agent 的行不记调用者名称：按子 Agent 分组时只看子 Agent，否则会多出一项"没有名字"的分组
            + "<if test=\"dimension == 'subAgent'\">AND caller_type = 'SUB_AGENT' </if>"
            + "GROUP BY cost_date, " + DIMENSION_GROUP_BY + " pricing_source"
            + "</script>")
    List<CostSpanGroupVO> selectGrouped(@Param("tenantId") Long tenantId,
                                        @Param("from") LocalDate from,
                                        @Param("to") LocalDate to,
                                        @Param("dimension") String dimension,
                                        @Param("spanType") String spanType);

    /**
     * 一段时间内有账本明细的执行数
     */
    @Select("SELECT COUNT(DISTINCT trace_uuid) FROM lumina_cost_span "
            + "WHERE tenant_id = #{tenantId} AND cost_date >= #{from} AND cost_date <= #{to}")
    long countTraces(@Param("tenantId") Long tenantId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    /**
     * 一段时间内、某个预算范围内的已发生费用（账本里的计价快照求和）
     *
     * <p>范围三选一：Agent / 发起人 / 会话；都不传即整个租户。
     */
    @Select("<script>"
            + "SELECT COALESCE(SUM(cost), 0) FROM lumina_cost_span "
            + "WHERE tenant_id = #{tenantId} AND cost_date &gt;= #{fromDate} "
            + "<if test=\"agentId != null\">AND agent_id = #{agentId} </if>"
            + "<if test=\"userId != null\">AND user_id = #{userId} </if>"
            + "<if test=\"conversationUuid != null\">AND conversation_uuid = #{conversationUuid} </if>"
            + "</script>")
    BigDecimal sumCost(@Param("tenantId") Long tenantId,
                       @Param("fromDate") LocalDate fromDate,
                       @Param("agentId") Long agentId,
                       @Param("userId") Long userId,
                       @Param("conversationUuid") String conversationUuid);

    /**
     * 分批删除早于截止日期的账本明细（后台清理任务跨租户执行，跳过租户插件）
     *
     * @param cutoff    截止日期（删除此日期之前的记录）
     * @param batchSize 每批删除上限
     * @return 实际删除的行数
     */
    @InterceptorIgnore(tenantLine = "true")
    @org.apache.ibatis.annotations.Delete(
            "DELETE FROM lumina_cost_span WHERE cost_date < #{cutoff} LIMIT #{batchSize}")
    int deleteOlderThan(@Param("cutoff") LocalDate cutoff, @Param("batchSize") int batchSize);

    /**
     * 某次执行的全部账本明细（按步骤序号）
     */
    @Select("SELECT * FROM lumina_cost_span WHERE trace_uuid = #{traceUuid} ORDER BY seq ASC")
    List<CostSpanDO> selectByTraceUuid(@Param("traceUuid") String traceUuid);

    /**
     * 账本从哪天开始有明细（升级前任务的回填行不算；没有明细时为空）
     */
    @Select("SELECT MIN(cost_date) FROM lumina_cost_span WHERE tenant_id = #{tenantId} AND caller_type <> 'TASK_BACKFILL'")
    LocalDate selectEarliestDate(@Param("tenantId") Long tenantId);
}
