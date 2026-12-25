package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.lumina.agent.api.dto.EvalGateDTO;
import io.lumina.agent.api.dto.EvaluationRunDTO;
import io.lumina.agent.api.vo.EvalGateVerdictVO;
import io.lumina.agent.api.vo.EvalGateVO;
import io.lumina.agent.evaluation.model.RunReport;
import io.lumina.agent.evaluation.model.ScoringMethod;
import io.lumina.agent.infrastructure.entity.EvalGateDO;
import io.lumina.agent.infrastructure.entity.EvalGateVerdictDO;
import io.lumina.agent.infrastructure.entity.EvaluationDatasetDO;
import io.lumina.agent.infrastructure.entity.EvaluationRunDO;
import io.lumina.agent.infrastructure.mapper.EvalGateMapper;
import io.lumina.agent.infrastructure.mapper.EvalGateVerdictMapper;
import io.lumina.agent.infrastructure.mapper.EvaluationDatasetMapper;
import io.lumina.agent.infrastructure.mapper.EvaluationRunMapper;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.EvalGateService;
import io.lumina.agent.service.EvaluationService;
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

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 评测门禁实现（D3）
 *
 * <p>判定（{@link #evaluate}，纯函数）：数据集没有用例 → FAIL；通过率低于门禁要求 → FAIL；
 * 有基线时回归用例数超过允许值 → FAIL；否则 PASS。回归用例数沿用批量回归的同一套口径
 * （{@link EvaluationServiceImpl#compareRegressed}：通过率下降超过 5 个百分点时按通过用例数的减少量计）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@Validated
@RequiredArgsConstructor
public class EvalGateServiceImpl implements EvalGateService {

    public static final String VERDICT_PASS = "PASS";
    public static final String VERDICT_FAIL = "FAIL";
    static final double EPSILON = 1e-9;

    private final EvalGateMapper gateMapper;
    private final EvalGateVerdictMapper verdictMapper;
    private final EvaluationRunMapper runMapper;
    private final EvaluationDatasetMapper datasetMapper;
    private final EvaluationService evaluationService;
    private final AgentService agentService;

    @Override
    public List<EvalGateVO> list() {
        List<EvalGateDO> rows = gateMapper.selectList(new LambdaQueryWrapper<EvalGateDO>()
                .eq(EvalGateDO::getTenantId, currentTenantId())
                .orderByDesc(EvalGateDO::getId));
        return rows.stream().map(this::toVO).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EvalGateVO create(EvalGateDTO dto) {
        validate(dto);
        EvalGateDO row = new EvalGateDO();
        fill(row, dto);
        row.setTenantId(currentTenantId());
        row.setCreateBy(BaseContext.getUserId());
        row.setCreateTime(LocalDateTime.now());
        row.setUpdateTime(LocalDateTime.now());
        row.setIsDeleted(0);
        gateMapper.insert(row);
        log.info("评测门禁已创建: id={}, name={}, dataset={}, agent={}, minPassRate={}, by={}",
                row.getId(), row.getName(), row.getDatasetId(), row.getAgentId(), row.getMinPassRate(), BaseContext.getUserId());
        return toVO(row);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EvalGateVO update(Long id, EvalGateDTO dto) {
        EvalGateDO existing = require(id);
        validate(dto);
        EvalGateDO row = new EvalGateDO();
        row.setId(existing.getId());
        fill(row, dto);
        row.setUpdateTime(LocalDateTime.now());
        gateMapper.updateById(row);
        log.info("评测门禁已更新: id={}, name={}, enabled={}, by={}", id, row.getName(), row.getEnabled(), BaseContext.getUserId());
        EvalGateDO updated = gateMapper.selectById(id);
        return toVO(updated != null ? updated : row);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        require(id);
        gateMapper.deleteById(id);
        log.info("评测门禁已删除: id={}, by={}", id, BaseContext.getUserId());
    }

    @Override
    public EvalGateVerdictVO check(Long gateId, String source) {
        EvalGateDO gate = require(gateId);
        if (gate.getEnabled() == null || gate.getEnabled() != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "门禁未启用: " + gate.getName());
        }
        EvaluationRunDTO runDto = new EvaluationRunDTO();
        runDto.setAgentId(gate.getAgentId());
        runDto.setScoringMethod(ScoringMethod.valueOf(gate.getScoringMethod()));
        runDto.setThreshold(gate.getThresholdValue().doubleValue());

        long start = System.currentTimeMillis();
        RunReport report = evaluationService.runEvaluation(gate.getDatasetId(), runDto);
        EvaluationRunDO current = report.getRunId() != null ? runMapper.selectById(report.getRunId()) : null;

        Long baselineRunId = gate.getBaselineRunId();
        if (baselineRunId == null) {
            EvaluationRunDO baseline = runMapper.selectOne(new LambdaQueryWrapper<EvaluationRunDO>()
                    .eq(EvaluationRunDO::getDatasetId, gate.getDatasetId())
                    .eq(EvaluationRunDO::getIsBaseline, 1)
                    .orderByDesc(EvaluationRunDO::getCreateTime).last("LIMIT 1"));
            baselineRunId = baseline != null ? baseline.getId() : null;
        }
        boolean hasBaseline = false;
        int regressed = 0;
        if (baselineRunId != null && current != null) {
            EvaluationRunDO baseline = runMapper.selectById(baselineRunId);
            if (baseline != null) {
                hasBaseline = true;
                regressed = EvaluationServiceImpl.compareRegressed(baseline, current);
            }
        }
        Outcome outcome = evaluate(report.getPassRate(), report.getTotalCases(), report.getPassedCases(),
                gate.getMinPassRate().doubleValue(), gate.getMaxRegressed() != null ? gate.getMaxRegressed() : 0,
                hasBaseline ? baselineRunId : null, regressed);

        EvalGateVerdictDO row = new EvalGateVerdictDO();
        row.setTenantId(currentTenantId());
        row.setGateId(gate.getId());
        row.setGateName(gate.getName());
        row.setDatasetId(gate.getDatasetId());
        row.setRunId(report.getRunId());
        row.setBaselineRunId(hasBaseline ? baselineRunId : null);
        row.setVerdict(outcome.verdict());
        row.setPassRate(toDecimal(report.getPassRate(), 2));
        row.setAvgScore(toDecimal(report.getAvgScore(), 4));
        row.setTotalCases(report.getTotalCases());
        row.setPassedCases(report.getPassedCases());
        row.setRegressedCases(outcome.regressed());
        row.setReasons(String.join("\n", outcome.reasons()));
        row.setTriggerSource(StringUtils.hasText(source) ? source.trim().toUpperCase() : "MANUAL");
        row.setCreateBy(BaseContext.getUserId());
        row.setCreateTime(LocalDateTime.now());
        verdictMapper.insert(row);
        log.info("评测门禁检查完成: gate={}, verdict={}, passRate={}, regressed={}, run={}, durationMs={}",
                gate.getName(), outcome.verdict(), report.getPassRate(), outcome.regressed(), report.getRunId(),
                System.currentTimeMillis() - start);
        return toVO(row);
    }

    @Override
    public PageResult<EvalGateVerdictVO> listVerdicts(Long gateId, int pageNum, int pageSize) {
        Page<EvalGateVerdictDO> page = verdictMapper.selectPage(new Page<>(pageNum, pageSize),
                new LambdaQueryWrapper<EvalGateVerdictDO>()
                        .eq(EvalGateVerdictDO::getTenantId, currentTenantId())
                        .eq(gateId != null, EvalGateVerdictDO::getGateId, gateId)
                        .orderByDesc(EvalGateVerdictDO::getId));
        PageResult<EvalGateVerdictVO> result = new PageResult<>();
        result.setPageNum(pageNum);
        result.setPageSize(pageSize);
        result.setTotal(page.getTotal());
        result.setPages((int) page.getPages());
        result.setList(page.getRecords().stream().map(EvalGateServiceImpl::toVO).toList());
        return result;
    }

    // ==================== 判定（纯函数） ====================

    /**
     * @param passRate      通过率（0..1）
     * @param totalCases    用例数
     * @param passedCases   通过用例数
     * @param minPassRate   门禁要求的最低通过率
     * @param maxRegressed  允许的回归用例数
     * @param baselineRunId 比对用的基线 run（空 = 没有基线，不做回归对比）
     * @param regressed     回归用例数
     */
    public record Outcome(String verdict, List<String> reasons, int regressed) {
    }

    static Outcome evaluate(double passRate, int totalCases, int passedCases, double minPassRate, int maxRegressed,
                            Long baselineRunId, int regressed) {
        boolean hasBaseline = baselineRunId != null;
        List<String> reasons = new ArrayList<>();
        boolean pass = true;
        if (totalCases <= 0) {
            pass = false;
            reasons.add("数据集没有用例，无法判定");
        }
        if (passRate + EPSILON < minPassRate) {
            pass = false;
            reasons.add(String.format("通过率 %s 低于门禁要求 %s（%d/%d 通过）",
                    formatRate(passRate, minPassRate), formatRate(minPassRate, passRate), passedCases, totalCases));
        }
        if (hasBaseline && regressed > maxRegressed) {
            pass = false;
            reasons.add(String.format("回归用例 %d 个，超过允许的 %d 个（基线 run #%d）", regressed, maxRegressed, baselineRunId));
        }
        if (pass) {
            reasons.add(String.format("通过率 %s ≥ 门禁要求 %s（%d/%d 通过）%s",
                    formatRate(passRate, minPassRate), formatRate(minPassRate, passRate), passedCases, totalCases,
                    hasBaseline ? "，回归用例 " + regressed + " ≤ " + maxRegressed : "；无基线，不做回归对比"));
        }
        return new Outcome(pass ? VERDICT_PASS : VERDICT_FAIL, reasons, regressed);
    }

    /**
     * 百分比文案：默认取整到整数百分点；只有本身不是整数百分点、取整后又与对照的数显示成同一个数的值才保留两位小数
     * （2/3 对门槛 0.67 →「通过率 66.67% 低于门禁要求 67%」），否则读起来是「67% 低于 67%」。
     */
    static String formatRate(double value, double other) {
        double percent = value * 100;
        long whole = Math.round(percent);
        if (Math.abs(percent - whole) < EPSILON || whole != Math.round(other * 100)) {
            return String.format("%.0f%%", percent);
        }
        return String.format("%.2f%%", percent);
    }

    // ==================== 内部 ====================

    private EvalGateDO require(Long id) {
        EvalGateDO row = id != null ? gateMapper.selectById(id) : null;
        if (row == null || !currentTenantId().equals(row.getTenantId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "评测门禁不存在: " + id);
        }
        return row;
    }

    private void validate(EvalGateDTO dto) {
        try {
            ScoringMethod.valueOf(dto.getScoringMethod());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的打分方式: " + dto.getScoringMethod()
                    + "（可选 " + Arrays.toString(ScoringMethod.values()) + "）");
        }
        EvaluationDatasetDO dataset = datasetMapper.selectById(dto.getDatasetId());
        if (dataset == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "数据集不存在: " + dto.getDatasetId());
        }
        agentService.getAgentById(dto.getAgentId());
        if (dto.getBaselineRunId() != null) {
            EvaluationRunDO baseline = runMapper.selectById(dto.getBaselineRunId());
            if (baseline == null || !currentTenantId().equals(baseline.getTenantId())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "基线 run 不存在: " + dto.getBaselineRunId());
            }
        }
    }

    private static void fill(EvalGateDO row, EvalGateDTO dto) {
        row.setName(dto.getName().trim());
        row.setDatasetId(dto.getDatasetId());
        row.setAgentId(dto.getAgentId());
        row.setScoringMethod(dto.getScoringMethod());
        row.setThresholdValue(toDecimal(dto.getThreshold() != null ? dto.getThreshold() : 0.7, 2));
        row.setMinPassRate(toDecimal(dto.getMinPassRate(), 2));
        row.setBaselineRunId(dto.getBaselineRunId());
        row.setMaxRegressed(dto.getMaxRegressed() != null ? dto.getMaxRegressed() : 0);
        row.setEnabled(dto.getEnabled() == null || dto.getEnabled() ? 1 : 0);
        row.setDescription(dto.getDescription());
    }

    private EvalGateVO toVO(EvalGateDO row) {
        EvalGateVO vo = new EvalGateVO();
        vo.setId(row.getId());
        vo.setName(row.getName());
        vo.setDatasetId(row.getDatasetId());
        vo.setAgentId(row.getAgentId());
        vo.setScoringMethod(row.getScoringMethod());
        vo.setThreshold(row.getThresholdValue());
        vo.setMinPassRate(row.getMinPassRate());
        vo.setBaselineRunId(row.getBaselineRunId());
        vo.setMaxRegressed(row.getMaxRegressed());
        vo.setEnabled(row.getEnabled() != null && row.getEnabled() == 1);
        vo.setDescription(row.getDescription());
        vo.setCreateTime(row.getCreateTime());
        vo.setUpdateTime(row.getUpdateTime());
        try {
            EvaluationDatasetDO dataset = row.getDatasetId() != null ? datasetMapper.selectById(row.getDatasetId()) : null;
            vo.setDatasetName(dataset != null ? dataset.getName() : null);
        } catch (RuntimeException e) {
            vo.setDatasetName(null);
        }
        return vo;
    }

    private static EvalGateVerdictVO toVO(EvalGateVerdictDO row) {
        EvalGateVerdictVO vo = new EvalGateVerdictVO();
        vo.setId(row.getId());
        vo.setGateId(row.getGateId());
        vo.setGateName(row.getGateName());
        vo.setDatasetId(row.getDatasetId());
        vo.setRunId(row.getRunId());
        vo.setBaselineRunId(row.getBaselineRunId());
        vo.setVerdict(row.getVerdict());
        vo.setPassRate(row.getPassRate());
        vo.setAvgScore(row.getAvgScore());
        vo.setTotalCases(row.getTotalCases());
        vo.setPassedCases(row.getPassedCases());
        vo.setRegressedCases(row.getRegressedCases());
        vo.setReasons(StringUtils.hasText(row.getReasons()) ? Arrays.asList(row.getReasons().split("\n")) : List.of());
        vo.setTriggerSource(row.getTriggerSource());
        vo.setCreateTime(row.getCreateTime());
        return vo;
    }

    private static BigDecimal toDecimal(double value, int scale) {
        return BigDecimal.valueOf(value).setScale(scale, java.math.RoundingMode.HALF_UP);
    }

    private static Long currentTenantId() {
        return BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
    }
}
