package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.lumina.agent.api.dto.PolicyRuleDTO;
import io.lumina.agent.api.vo.PolicyRuleVO;
import io.lumina.agent.infrastructure.entity.PolicyRuleDO;
import io.lumina.agent.infrastructure.mapper.PolicyRuleMapper;
import io.lumina.agent.policy.PolicyEffect;
import io.lumina.agent.policy.PolicyPatternType;
import io.lumina.agent.policy.PolicyRule;
import io.lumina.agent.policy.PolicyRuleCompiler;
import io.lumina.agent.service.PolicyRuleService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.PageResult;
import io.lumina.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 策略规则管理实现（D6）
 *
 * <p>规则落库前统一经过 {@link PolicyRule#of} 校验（效果 / 匹配方式 / 匹配内容当场编译），坏规则进不了库。
 * 请求线程上的增删改查走租户插件；运行时读取（{@link #enabledFor}）显式带租户、跳过租户插件。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@Validated
@RequiredArgsConstructor
public class PolicyRuleServiceImpl implements PolicyRuleService {

    private final PolicyRuleMapper policyRuleMapper;
    private final PolicyRuleCompiler policyRuleCompiler;

    @Override
    public PageResult<PolicyRuleVO> page(String effect, Boolean enabled, String keyword, int pageNum, int pageSize) {
        LambdaQueryWrapper<PolicyRuleDO> wrapper = Wrappers.<PolicyRuleDO>lambdaQuery();
        if (StringUtils.hasText(effect)) {
            wrapper.eq(PolicyRuleDO::getEffect, effect.trim().toUpperCase());
        }
        if (enabled != null) {
            wrapper.eq(PolicyRuleDO::getEnabled, enabled ? 1 : 0);
        }
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(PolicyRuleDO::getName, kw).or().like(PolicyRuleDO::getPattern, kw));
        }
        wrapper.orderByAsc(PolicyRuleDO::getSortOrder).orderByAsc(PolicyRuleDO::getId);
        Page<PolicyRuleDO> page = policyRuleMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        PageResult<PolicyRuleVO> result = new PageResult<>();
        result.setPageNum(pageNum);
        result.setPageSize(pageSize);
        result.setTotal(page.getTotal());
        result.setPages((int) page.getPages());
        result.setList(page.getRecords().stream().map(PolicyRuleServiceImpl::toVO).toList());
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PolicyRuleVO create(PolicyRuleDTO dto) {
        PolicyRule validated = validate(dto);
        PolicyRuleDO row = new PolicyRuleDO();
        fill(row, validated, dto);
        row.setTenantId(currentTenant());
        row.setCreateBy(BaseContext.getUserId());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        row.setDeleted(0);
        policyRuleMapper.insert(row);
        log.info("策略规则已创建: id={}, name={}, effect={}, by={}", row.getId(), row.getName(), row.getEffect(),
                BaseContext.getUserId());
        return toVO(row);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PolicyRuleVO update(Long id, PolicyRuleDTO dto) {
        PolicyRuleDO existing = require(id);
        PolicyRule validated = validate(dto);
        PolicyRuleDO row = new PolicyRuleDO();
        row.setId(existing.getId());
        fill(row, validated, dto);
        row.setUpdateTime(LocalDateTime.now());
        policyRuleMapper.updateById(row);
        log.info("策略规则已更新: id={}, name={}, effect={}, enabled={}, by={}", id, validated.getName(),
                validated.getEffect(), validated.isEnabled(), BaseContext.getUserId());
        PolicyRuleDO updated = policyRuleMapper.selectById(id);
        return toVO(updated != null ? updated : row);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        require(id);
        policyRuleMapper.deleteById(id);
        log.info("策略规则已删除: id={}, by={}", id, BaseContext.getUserId());
    }

    @Override
    public PolicyRuleCompiler.CompileResult compile(String text) {
        return policyRuleCompiler.compile(text);
    }

    @Override
    public List<PolicyRule> enabledFor(Long tenantId, Long agentId) {
        List<PolicyRuleDO> rows = policyRuleMapper.selectEnabled(tenantId != null ? tenantId : 0L, agentId);
        List<PolicyRule> rules = new ArrayList<>(rows.size());
        for (PolicyRuleDO row : rows) {
            try {
                rules.add(toDomain(row));
            } catch (IllegalArgumentException e) {
                // 存量行存坏了（如手工改库）：跳过并告警，不影响其它规则
                log.warn("策略规则不合法，已跳过: id={}, name={}, error={}", row.getId(), row.getName(), e.getMessage());
            }
        }
        return List.copyOf(rules);
    }

    // ==================== 辅助 ====================

    private PolicyRuleDO require(Long id) {
        PolicyRuleDO existing = id != null ? policyRuleMapper.selectById(id) : null;
        if (existing == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "策略规则不存在: " + id);
        }
        return existing;
    }

    /** 用领域校验（{@link PolicyRule#of}）把 DTO 变成一条合法的规则 */
    private static PolicyRule validate(PolicyRuleDTO dto) {
        PolicyEffect effect = PolicyEffect.of(dto.getEffect());
        if (effect == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的策略效果: " + dto.getEffect()
                    + "（可选 REDACT_INPUT / REDACT_OUTPUT / SUPPRESS_OUTPUT / INTERRUPT_OUTPUT）");
        }
        PolicyPatternType patternType = PolicyPatternType.of(dto.getPatternType());
        if (patternType == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的匹配方式: " + dto.getPatternType()
                    + "（可选 KEYWORD / REGEX / PII）");
        }
        try {
            return PolicyRule.of(null, null, dto.getName(), dto.getDescription(), effect, patternType,
                    dto.getPattern(), dto.getReplacement(), dto.getAgentId(), dto.getSourceText(),
                    dto.getEnabled() == null || dto.getEnabled(), dto.getSortOrder() != null ? dto.getSortOrder() : 0);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, e.getMessage());
        }
    }

    private static void fill(PolicyRuleDO row, PolicyRule rule, PolicyRuleDTO dto) {
        row.setName(rule.getName());
        row.setDescription(dto.getDescription());
        row.setEffect(rule.getEffect().name());
        row.setPatternType(rule.getPatternType().name());
        row.setPattern(rule.getPattern());
        row.setReplacement(dto.getReplacement());
        row.setAgentId(dto.getAgentId());
        row.setSourceText(dto.getSourceText());
        row.setEnabled(rule.isEnabled() ? 1 : 0);
        row.setSortOrder(rule.getSortOrder());
    }

    static PolicyRule toDomain(PolicyRuleDO row) {
        return PolicyRule.of(row.getId(), row.getTenantId(), row.getName(), row.getDescription(),
                PolicyEffect.of(row.getEffect()), PolicyPatternType.of(row.getPatternType()), row.getPattern(),
                row.getReplacement(), row.getAgentId(), row.getSourceText(),
                row.getEnabled() != null && row.getEnabled() == 1, row.getSortOrder() != null ? row.getSortOrder() : 0);
    }

    static PolicyRuleVO toVO(PolicyRuleDO row) {
        PolicyRuleVO vo = new PolicyRuleVO();
        vo.setId(row.getId());
        vo.setName(row.getName());
        vo.setDescription(row.getDescription());
        vo.setEffect(row.getEffect());
        vo.setPatternType(row.getPatternType());
        vo.setPattern(row.getPattern());
        vo.setReplacement(row.getReplacement());
        vo.setAgentId(row.getAgentId());
        vo.setSourceText(row.getSourceText());
        vo.setEnabled(row.getEnabled() != null && row.getEnabled() == 1);
        vo.setSortOrder(row.getSortOrder());
        vo.setCreateTime(row.getCreateTime());
        vo.setUpdateTime(row.getUpdateTime());
        return vo;
    }

    private static Long currentTenant() {
        return BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
    }
}
