package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.PolicyWithheldDO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 策略扣留台账 Mapper（D6 suppressOutput）
 *
 * <p>写入发生在执行线程上（没有请求线程的租户上下文时按平台租户 0）：标注 {@code @InterceptorIgnore} 跳过租户插件、
 * 由 SQL 显式携带 tenant_id；读取（复核列表 / 详情 / 属主查询）在请求线程上走 BaseMapper + 租户插件。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface PolicyWithheldMapper extends BaseMapper<PolicyWithheldDO> {

    /** 写入一条待复核的扣留记录 */
    @InterceptorIgnore(tenantLine = "true")
    @Insert("INSERT INTO lumina_policy_withheld (tenant_id, review_id, agent_id, conversation_uuid, user_id, trace_uuid, " +
            "rule_id, rule_name, reason, content, status) VALUES (#{tenantId}, #{reviewId}, #{agentId}, #{conversationUuid}, " +
            "#{userId}, #{traceUuid}, #{ruleId}, #{ruleName}, #{reason}, #{content}, #{status})")
    int insertWithheld(PolicyWithheldDO row);

    /**
     * 复核决定（只对仍处于 PENDING 的记录生效：先到先得）
     *
     * @return 影响行数（0 = 不存在或已被处理）
     */
    @Update("UPDATE lumina_policy_withheld SET status = #{status}, reviewer_id = #{reviewerId}, " +
            "review_comment = #{comment}, decided_at = #{decidedAt} " +
            "WHERE review_id = #{reviewId} AND tenant_id = #{tenantId} AND status = 'PENDING'")
    int decide(@Param("reviewId") String reviewId, @Param("tenantId") Long tenantId, @Param("status") String status,
               @Param("reviewerId") Long reviewerId, @Param("comment") String comment,
               @Param("decidedAt") LocalDateTime decidedAt);
}
