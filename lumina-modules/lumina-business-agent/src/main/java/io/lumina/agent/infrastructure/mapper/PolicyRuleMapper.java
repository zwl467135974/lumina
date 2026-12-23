package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.PolicyRuleDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 策略规则 Mapper（D6）
 *
 * <p>运行时读取发生在执行线程上（异步任务线程有登录上下文，分享 / 匿名入口是平台租户 0）：
 * 显式带 tenant_id、跳过租户插件，与策略写入 / 清理由请求线程或后台线程做时口径一致。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface PolicyRuleMapper extends BaseMapper<PolicyRuleDO> {

    /**
     * 运行时用：某租户下启用的规则，按顺序（sortOrder、id）——作用于指定 Agent 或全部 Agent 的
     *
     * @param tenantId 租户
     * @param agentId  Agent ID（可空）
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT * FROM lumina_policy_rule WHERE tenant_id = #{tenantId} AND enabled = 1 AND deleted = 0 " +
            "AND (agent_id IS NULL OR agent_id = #{agentId}) ORDER BY sort_order ASC, id ASC")
    List<PolicyRuleDO> selectEnabled(@Param("tenantId") Long tenantId, @Param("agentId") Long agentId);
}
