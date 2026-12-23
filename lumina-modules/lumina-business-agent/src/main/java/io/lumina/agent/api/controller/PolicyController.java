package io.lumina.agent.api.controller;

import io.lumina.agent.api.dto.PolicyCompileDTO;
import io.lumina.agent.api.dto.PolicyDecideDTO;
import io.lumina.agent.api.dto.PolicyRuleDTO;
import io.lumina.agent.api.vo.PolicyCompileVO;
import io.lumina.agent.api.vo.PolicyRuleVO;
import io.lumina.agent.api.vo.PolicyWithheldVO;
import io.lumina.agent.policy.PolicyRuleCompiler;
import io.lumina.agent.service.PolicyRuleService;
import io.lumina.agent.service.PolicyWithheldService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.PageResult;
import io.lumina.common.core.R;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.audit.annotation.Audit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 策略护栏（D6 输出侧策略效果）：策略规则管理 + 自然语言编译 + 扣留复核
 *
 * <p>规则：查看要 {@code system:policy}，增删改与编译要 {@code system:policy:manage}；
 * 扣留复核列表 / 详情 / 决定要 {@code system:policy:review}；
 * 属主看自己的扣留记录（{@code /withheld/mine} 与取回原文）要能执行 Agent 或持有复核权限，服务层再按属主校验。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/policy")
@RequiredArgsConstructor
@Validated
@Tag(name = "策略护栏", description = "输出侧策略效果：脱敏 / 扣留 / 中断 / 自然语言编译")
public class PolicyController {

    private final PolicyRuleService policyRuleService;
    private final PolicyWithheldService policyWithheldService;

    // ==================== 策略规则 ====================

    @RequirePermission("system:policy")
    @Operation(summary = "分页查询策略规则")
    @GetMapping("/rules")
    public R<PageResult<PolicyRuleVO>> pageRules(
            @RequestParam(required = false) String effect,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") @Min(1) Integer pageNum,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) Integer pageSize) {
        return R.success(policyRuleService.page(effect, enabled, keyword, pageNum, pageSize));
    }

    @Audit(module = "policy", action = "CREATE", description = "新建策略规则")
    @RequirePermission("system:policy:manage")
    @Operation(summary = "新建策略规则")
    @PostMapping("/rules")
    public R<PolicyRuleVO> createRule(@Valid @RequestBody PolicyRuleDTO dto) {
        log.info("新建策略规则: name={}, effect={}, patternType={}", dto.getName(), dto.getEffect(), dto.getPatternType());
        return R.success(policyRuleService.create(dto));
    }

    @Audit(module = "policy", action = "UPDATE", description = "修改策略规则")
    @RequirePermission("system:policy:manage")
    @Operation(summary = "修改策略规则")
    @PutMapping("/rules/{id}")
    public R<PolicyRuleVO> updateRule(@PathVariable("id") Long id, @Valid @RequestBody PolicyRuleDTO dto) {
        log.info("修改策略规则: id={}, name={}", id, dto.getName());
        return R.success(policyRuleService.update(id, dto));
    }

    @Audit(module = "policy", action = "DELETE", description = "删除策略规则")
    @RequirePermission("system:policy:manage")
    @Operation(summary = "删除策略规则")
    @DeleteMapping("/rules/{id}")
    public R<Void> deleteRule(@PathVariable("id") Long id) {
        log.info("删除策略规则: id={}", id);
        policyRuleService.delete(id);
        return R.success();
    }

    @Audit(module = "policy", action = "COMPILE", description = "自然语言编译策略规则")
    @RequirePermission("system:policy:manage")
    @Operation(summary = "自然语言编译成规则草稿（不保存）")
    @PostMapping("/rules/compile")
    public R<PolicyCompileVO> compileRules(@Valid @RequestBody PolicyCompileDTO dto) {
        log.info("自然语言编译策略规则: chars={}", dto.getText().length());
        try {
            PolicyRuleCompiler.CompileResult result = policyRuleService.compile(dto.getText());
            return R.success(new PolicyCompileVO(result.drafts(), result.warnings()));
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("策略规则编译失败: {}", e.getMessage());
            throw new BusinessException(ErrorCode.BAD_REQUEST, "策略编译失败: " + e.getMessage());
        }
    }

    // ==================== 扣留复核 ====================

    @RequirePermission("system:policy:review")
    @Operation(summary = "扣留复核列表（不含原文）")
    @GetMapping("/withheld")
    public R<PageResult<PolicyWithheldVO>> pageWithheld(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") @Min(1) Integer pageNum,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) Integer pageSize) {
        return R.success(policyWithheldService.page(status, pageNum, pageSize));
    }

    @RequirePermission("system:policy:review")
    @Operation(summary = "扣留复核详情（含原文）")
    @GetMapping("/withheld/{reviewId}")
    public R<PolicyWithheldVO> withheldDetail(@PathVariable("reviewId") String reviewId) {
        return R.success(policyWithheldService.detail(reviewId));
    }

    @Audit(module = "policy", action = "REVIEW", description = "复核被扣留的响应")
    @RequirePermission("system:policy:review")
    @Operation(summary = "复核决定：通过 / 拒绝")
    @PostMapping("/withheld/{reviewId}/decide")
    public R<PolicyWithheldVO> decideWithheld(@PathVariable("reviewId") String reviewId,
                                              @Valid @RequestBody PolicyDecideDTO dto) {
        log.info("复核扣留记录: reviewId={}, approved={}", reviewId, dto.getApproved());
        return R.success(policyWithheldService.decide(reviewId, dto.getApproved(), dto.getComment()));
    }

    @RequirePermission({"agent:execute", "agent:list", "system:policy:review"})
    @Operation(summary = "我的扣留记录（复核通过后带原文）")
    @GetMapping("/withheld/mine")
    public R<List<PolicyWithheldVO>> myWithheld(@RequestParam(defaultValue = "20") @Min(1) @Max(100) Integer limit) {
        return R.success(policyWithheldService.mine(limit));
    }

    @RequirePermission({"agent:execute", "agent:list", "system:policy:review"})
    @Operation(summary = "按复核单号取回原文（属主复核通过后 / 复核人随时）")
    @GetMapping("/withheld/{reviewId}/content")
    public R<PolicyWithheldVO> withheldContent(@PathVariable("reviewId") String reviewId) {
        return R.success(policyWithheldService.content(reviewId));
    }
}
