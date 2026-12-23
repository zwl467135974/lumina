package io.lumina.agent.service;

import io.lumina.agent.api.dto.PolicyRuleDTO;
import io.lumina.agent.api.vo.PolicyRuleVO;
import io.lumina.agent.policy.PolicyRule;
import io.lumina.agent.policy.PolicyRuleCompiler;
import io.lumina.common.core.PageResult;

import java.util.List;

/**
 * 策略规则管理（D6）：规则的增删改查 + 自然语言编译 + 运行时读取
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface PolicyRuleService {

    /** 分页查询（可按效果 / 启用状态 / 关键字过滤） */
    PageResult<PolicyRuleVO> page(String effect, Boolean enabled, String keyword, int pageNum, int pageSize);

    PolicyRuleVO create(PolicyRuleDTO dto);

    PolicyRuleVO update(Long id, PolicyRuleDTO dto);

    void delete(Long id);

    /** 自然语言编译成规则草稿（不保存） */
    PolicyRuleCompiler.CompileResult compile(String text);

    /**
     * 运行时用：某租户 + Agent 的启用规则（领域对象，按 sortOrder、id 排好序；存坏了的存量行跳过并告警）
     */
    List<PolicyRule> enabledFor(Long tenantId, Long agentId);
}
