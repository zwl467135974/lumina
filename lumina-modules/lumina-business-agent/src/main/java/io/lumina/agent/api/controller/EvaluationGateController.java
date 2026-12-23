package io.lumina.agent.api.controller;

import io.lumina.agent.api.dto.EvalGateDTO;
import io.lumina.agent.api.dto.TraceSampleDTO;
import io.lumina.agent.api.dto.TraceToDatasetDTO;
import io.lumina.agent.api.vo.EvalDatasetCaseVO;
import io.lumina.agent.api.vo.EvalGateVerdictVO;
import io.lumina.agent.api.vo.EvalGateVO;
import io.lumina.agent.api.vo.TraceSampleVO;
import io.lumina.agent.api.vo.TraceScoreVO;
import io.lumina.agent.service.EvalGateService;
import io.lumina.agent.service.TraceScoreService;
import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.PageResult;
import io.lumina.common.core.R;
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
 * 评测门禁与轨迹抽样评分（D3）
 *
 * <p>门禁：规则增删改（evaluation:create / evaluation:delete）、检查（evaluation:run，同步跑一次数据集评测）、
 * 历史结论（evaluation:list）；CI 脚本调 {@code POST /gates/{id}/check} 按 verdict 决定退出码。
 * 轨迹评分：抽样评审（evaluation:run）、列表（evaluation:list）、转数据集用例（evaluation:run）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/evaluations")
@RequiredArgsConstructor
@Validated
@Tag(name = "评测门禁", description = "评测门禁规则 / 结论 / 轨迹抽样评分 / bad case 转数据集")
public class EvaluationGateController {

    private final EvalGateService evalGateService;
    private final TraceScoreService traceScoreService;

    // ==================== 门禁 ====================

    @RequirePermission("evaluation:list")
    @Operation(summary = "评测门禁列表")
    @GetMapping("/gates")
    public R<List<EvalGateVO>> listGates() {
        return R.success(evalGateService.list());
    }

    @Audit(module = "evaluation", action = "CREATE", description = "新建评测门禁")
    @RequirePermission("evaluation:create")
    @Operation(summary = "新建评测门禁")
    @PostMapping("/gates")
    public R<EvalGateVO> createGate(@Valid @RequestBody EvalGateDTO dto) {
        log.info("新建评测门禁: name={}, datasetId={}, agentId={}", dto.getName(), dto.getDatasetId(), dto.getAgentId());
        return R.success(evalGateService.create(dto));
    }

    @Audit(module = "evaluation", action = "UPDATE", description = "修改评测门禁")
    @RequirePermission("evaluation:create")
    @Operation(summary = "修改评测门禁")
    @PutMapping("/gates/{id}")
    public R<EvalGateVO> updateGate(@PathVariable("id") Long id, @Valid @RequestBody EvalGateDTO dto) {
        log.info("修改评测门禁: id={}, name={}", id, dto.getName());
        return R.success(evalGateService.update(id, dto));
    }

    @Audit(module = "evaluation", action = "DELETE", description = "删除评测门禁")
    @RequirePermission("evaluation:delete")
    @Operation(summary = "删除评测门禁")
    @DeleteMapping("/gates/{id}")
    public R<Void> deleteGate(@PathVariable("id") Long id) {
        log.info("删除评测门禁: id={}", id);
        evalGateService.delete(id);
        return R.success();
    }

    @Audit(module = "evaluation", action = "EXECUTE", description = "执行评测门禁")
    @RequirePermission("evaluation:run")
    @Operation(summary = "执行一次门禁检查（同步跑数据集评测，返回 PASS / FAIL 与原因）")
    @PostMapping("/gates/{id}/check")
    public R<EvalGateVerdictVO> checkGate(@PathVariable("id") Long id,
                                          @RequestParam(value = "source", required = false) String source) {
        log.info("执行评测门禁: gateId={}, source={}", id, source);
        return R.success(evalGateService.check(id, source));
    }

    @RequirePermission("evaluation:list")
    @Operation(summary = "门禁历史结论")
    @GetMapping("/gates/{id}/verdicts")
    public R<PageResult<EvalGateVerdictVO>> listVerdicts(@PathVariable("id") Long id,
                                                         @RequestParam(defaultValue = "1") @Min(1) Integer pageNum,
                                                         @RequestParam(defaultValue = "10") @Min(1) @Max(100) Integer pageSize) {
        return R.success(evalGateService.listVerdicts(id, pageNum, pageSize));
    }

    // ==================== 轨迹抽样评分 ====================

    @Audit(module = "evaluation", action = "EXECUTE", description = "轨迹抽样评分")
    @RequirePermission("evaluation:run")
    @Operation(summary = "抽样评审最近的执行轨迹（LLM 打分 + 理由；同一条轨迹只评一次）")
    @PostMapping("/trace-scores/sample")
    public R<TraceSampleVO> sampleTraces(@RequestBody(required = false) @Valid TraceSampleDTO dto) {
        log.info("轨迹抽样评分: agentId={}, limit={}, onlyFailed={}",
                dto != null ? dto.getAgentId() : null, dto != null ? dto.getLimit() : null,
                dto != null ? dto.getOnlyFailed() : null);
        return R.success(traceScoreService.sample(dto));
    }

    @RequirePermission("evaluation:list")
    @Operation(summary = "轨迹评分列表")
    @GetMapping("/trace-scores")
    public R<PageResult<TraceScoreVO>> listTraceScores(@RequestParam(required = false) Long agentId,
                                                       @RequestParam(required = false) Boolean passed,
                                                       @RequestParam(defaultValue = "1") @Min(1) Integer pageNum,
                                                       @RequestParam(defaultValue = "10") @Min(1) @Max(100) Integer pageSize) {
        return R.success(traceScoreService.page(agentId, passed, pageNum, pageSize));
    }

    @Audit(module = "evaluation", action = "CREATE", description = "轨迹评分样本转数据集用例")
    @RequirePermission("evaluation:run")
    @Operation(summary = "把一条轨迹评分样本转成数据集用例（期望回答由调用方给出）")
    @PostMapping("/trace-scores/{id}/to-dataset")
    public R<EvalDatasetCaseVO> traceScoreToDataset(@PathVariable("id") Long id, @Valid @RequestBody TraceToDatasetDTO dto) {
        log.info("轨迹评分样本转数据集用例: scoreId={}, datasetId={}", id, dto.getDatasetId());
        return R.success(traceScoreService.toDataset(id, dto));
    }
}
