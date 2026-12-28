package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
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
import io.lumina.agent.service.EvaluationService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 评测门禁服务单元测试（D3）
 *
 * <p>固定住判定语义：通过率低于门禁要求 FAIL、有基线时回归用例超过允许值 FAIL、没有用例 FAIL、其余 PASS；
 * 检查时用刚产生的 run 与基线（门禁指定的优先，否则数据集当前基线）比对，结论落库带原因。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class EvalGateServiceImplTest {

    private EvalGateMapper gateMapper;
    private EvalGateVerdictMapper verdictMapper;
    private EvaluationRunMapper runMapper;
    private EvaluationDatasetMapper datasetMapper;
    private EvaluationService evaluationService;
    private AgentService agentService;
    private EvalGateServiceImpl service;

    @BeforeEach
    void setUp() {
        MybatisConfiguration config = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        TableInfoHelper.initTableInfo(assistant, EvalGateDO.class);
        TableInfoHelper.initTableInfo(assistant, EvalGateVerdictDO.class);
        TableInfoHelper.initTableInfo(assistant, EvaluationRunDO.class);
        gateMapper = Mockito.mock(EvalGateMapper.class);
        verdictMapper = Mockito.mock(EvalGateVerdictMapper.class);
        runMapper = Mockito.mock(EvaluationRunMapper.class);
        datasetMapper = Mockito.mock(EvaluationDatasetMapper.class);
        evaluationService = Mockito.mock(EvaluationService.class);
        agentService = Mockito.mock(AgentService.class);
        service = new EvalGateServiceImpl(gateMapper, verdictMapper, runMapper, datasetMapper, evaluationService, agentService);
        BaseContext.setTenantId(1L);
        BaseContext.setUserId(10L);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static EvalGateDO gate(int enabled) {
        EvalGateDO gate = new EvalGateDO();
        gate.setId(7L);
        gate.setTenantId(1L);
        gate.setName("发布门禁");
        gate.setDatasetId(3L);
        gate.setAgentId(2L);
        gate.setScoringMethod("CONTAINS");
        gate.setThresholdValue(BigDecimal.valueOf(0.70));
        gate.setMinPassRate(BigDecimal.valueOf(0.80));
        gate.setMaxRegressed(0);
        gate.setEnabled(enabled);
        return gate;
    }

    private static EvaluationRunDO run(long id, double passRate, int passed, int total) {
        EvaluationRunDO run = new EvaluationRunDO();
        run.setId(id);
        run.setTenantId(1L);
        run.setPassRate(BigDecimal.valueOf(passRate));
        run.setPassedCases(passed);
        run.setTotalCases(total);
        return run;
    }

    @Test
    void verdictIsPassWhenPassRateMeetsTheGateAndNoBaseline() {
        var outcome = EvalGateServiceImpl.evaluate(0.90, 10, 9, 0.80, 0, null, 0);

        assertThat(outcome.verdict()).isEqualTo("PASS");
        assertThat(outcome.reasons()).hasSize(1);
        assertThat(outcome.reasons().get(0)).contains("90%").contains("80%");
    }

    @Test
    void verdictIsFailWhenPassRateIsBelowTheGate() {
        var outcome = EvalGateServiceImpl.evaluate(0.60, 10, 6, 0.80, 0, null, 0);

        assertThat(outcome.verdict()).isEqualTo("FAIL");
        assertThat(outcome.reasons().get(0)).contains("通过率 60%").contains("低于门禁要求 80%").contains("6/10");
    }

    @Test
    void reasonKeepsTwoDecimalsWhenBothRatesWouldRoundToTheSameWholePercent() {
        // 2/3 = 66.67% 对门槛 67%：取整后都显示 67%，原因里通过率要带上小数，否则读起来是「67% 低于 67%」
        var below = EvalGateServiceImpl.evaluate(2.0 / 3, 3, 2, 0.67, 0, null, 0);
        assertThat(below.verdict()).isEqualTo("FAIL");
        assertThat(below.reasons().get(0)).contains("通过率 66.67%").contains("低于门禁要求 67%").contains("2/3");

        // 刚好达标（2/3 ≥ 66.5%）走通过文案，两个数同样带小数
        var met = EvalGateServiceImpl.evaluate(2.0 / 3, 3, 2, 0.665, 0, null, 0);
        assertThat(met.verdict()).isEqualTo("PASS");
        assertThat(met.reasons().get(0)).contains("通过率 66.67%").contains("≥ 门禁要求 66.50%");

        // 取整后本来就不相同的两个数保持整数百分点
        assertThat(EvalGateServiceImpl.formatRate(0.60, 0.80)).isEqualTo("60%");
        assertThat(EvalGateServiceImpl.formatRate(0.80, 0.80)).isEqualTo("80%");
    }

    @Test
    void verdictIsFailWhenRegressedCasesExceedTheAllowance() {
        var over = EvalGateServiceImpl.evaluate(0.90, 10, 9, 0.80, 0, 100L, 2);
        assertThat(over.verdict()).isEqualTo("FAIL");
        assertThat(over.reasons().get(0)).contains("回归用例 2 个").contains("超过允许的 0 个").contains("#100");

        var within = EvalGateServiceImpl.evaluate(0.90, 10, 9, 0.80, 2, 100L, 2);
        assertThat(within.verdict()).isEqualTo("PASS");
        assertThat(within.reasons().get(0)).contains("回归用例 2 ≤ 2");
    }

    @Test
    void verdictIsFailWhenTheDatasetHasNoCases() {
        var outcome = EvalGateServiceImpl.evaluate(0.0, 0, 0, 0.80, 0, null, 0);

        assertThat(outcome.verdict()).isEqualTo("FAIL");
        assertThat(outcome.reasons()).anyMatch(r -> r.contains("没有用例"));
    }

    @Test
    void checkRunsTheEvaluationComparesWithTheDatasetBaselineAndPersistsTheVerdict() {
        when(gateMapper.selectById(7L)).thenReturn(gate(1));
        RunReport report = new RunReport();
        report.setRunId(55L);
        report.setPassRate(0.50);
        report.setAvgScore(0.55);
        report.setTotalCases(2);
        report.setPassedCases(1);
        when(evaluationService.runEvaluation(eq(3L), any(EvaluationRunDTO.class))).thenReturn(report);
        when(runMapper.selectById(55L)).thenReturn(run(55, 0.50, 1, 2));
        when(runMapper.selectList(any(Wrapper.class))).thenReturn(List.of(run(100, 1.00, 2, 2)));
        when(runMapper.selectById(100L)).thenReturn(run(100, 1.00, 2, 2));

        EvalGateVerdictVO verdict = service.check(7L, "ci");

        assertThat(verdict.getVerdict()).isEqualTo("FAIL");
        assertThat(verdict.getRunId()).isEqualTo(55L);
        assertThat(verdict.getBaselineRunId()).isEqualTo(100L);
        assertThat(verdict.getRegressedCases()).isEqualTo(1);
        assertThat(verdict.getTriggerSource()).isEqualTo("CI");
        assertThat(verdict.getReasons()).anyMatch(r -> r.contains("低于门禁要求"))
                .anyMatch(r -> r.contains("回归用例 1 个"));
        ArgumentCaptor<EvalGateVerdictDO> captor = ArgumentCaptor.forClass(EvalGateVerdictDO.class);
        verify(verdictMapper).insert(captor.capture());
        assertThat(captor.getValue().getTenantId()).isEqualTo(1L);
        assertThat(captor.getValue().getCreateBy()).isEqualTo(10L);
        assertThat(captor.getValue().getVerdict()).isEqualTo("FAIL");
        // 打分方式与分数线按门禁配置传给评测
        ArgumentCaptor<EvaluationRunDTO> runDto = ArgumentCaptor.forClass(EvaluationRunDTO.class);
        verify(evaluationService).runEvaluation(eq(3L), runDto.capture());
        assertThat(runDto.getValue().getScoringMethod()).isEqualTo(ScoringMethod.CONTAINS);
        assertThat(runDto.getValue().getThreshold()).isEqualTo(0.70);
        assertThat(runDto.getValue().getAgentId()).isEqualTo(2L);
    }

    @Test
    void checkUsesTheGateBaselineWhenConfigured() {
        EvalGateDO gate = gate(1);
        gate.setBaselineRunId(200L);
        when(gateMapper.selectById(7L)).thenReturn(gate);
        RunReport report = new RunReport();
        report.setRunId(56L);
        report.setPassRate(1.0);
        report.setAvgScore(1.0);
        report.setTotalCases(1);
        report.setPassedCases(1);
        when(evaluationService.runEvaluation(eq(3L), any(EvaluationRunDTO.class))).thenReturn(report);
        when(runMapper.selectById(56L)).thenReturn(run(56, 1.00, 1, 1));
        when(runMapper.selectById(200L)).thenReturn(run(200, 1.00, 1, 1));

        EvalGateVerdictVO verdict = service.check(7L, null);

        assertThat(verdict.getVerdict()).isEqualTo("PASS");
        assertThat(verdict.getBaselineRunId()).isEqualTo(200L);
        assertThat(verdict.getTriggerSource()).isEqualTo("MANUAL");
        assertThat(verdict.getReasons().get(0)).contains("≥ 门禁要求");
    }

    @Test
    void deletingAGateRemovesItsVerdicts() {
        when(gateMapper.selectById(7L)).thenReturn(gate(1));

        service.delete(7L);

        // 门禁是逻辑删除、结论表没有删除标记：结论要随门禁一起清掉，否则既查不到也删不掉
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<EvalGateVerdictDO>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(verdictMapper).delete(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("gate_id");
        assertThat(captor.getValue().getParamNameValuePairs().values()).containsExactly(7L);
        verify(gateMapper).deleteById(7L);
    }

    @Test
    void checkingADisabledGateIsAConflict() {
        when(gateMapper.selectById(7L)).thenReturn(gate(0));

        assertThatThrownBy(() -> service.check(7L, "CI"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("未启用");
    }

    @Test
    void createValidatesTheScoringMethodDatasetAndAgent() {
        EvalGateDTO dto = new EvalGateDTO();
        dto.setName("门禁");
        dto.setDatasetId(3L);
        dto.setAgentId(2L);
        dto.setScoringMethod("NOPE");
        dto.setMinPassRate(0.8);
        assertThatThrownBy(() -> service.create(dto))
                .isInstanceOf(BusinessException.class).hasMessageContaining("不支持的打分方式");

        dto.setScoringMethod("CONTAINS");
        when(datasetMapper.selectById(3L)).thenReturn(null);
        assertThatThrownBy(() -> service.create(dto))
                .isInstanceOf(BusinessException.class).hasMessageContaining("数据集不存在");

        EvaluationDatasetDO dataset = new EvaluationDatasetDO();
        dataset.setId(3L);
        dataset.setName("基础集");
        dataset.setTenantId(1L);
        when(datasetMapper.selectById(3L)).thenReturn(dataset);
        when(agentService.getAgentById(2L)).thenReturn(new io.lumina.agent.domain.model.Agent());
        when(gateMapper.insert(any(EvalGateDO.class))).thenAnswer(inv -> {
            ((EvalGateDO) inv.getArgument(0)).setId(9L);
            return 1;
        });

        EvalGateVO vo = service.create(dto);

        assertThat(vo.getId()).isEqualTo(9L);
        assertThat(vo.getDatasetName()).isEqualTo("基础集");
        ArgumentCaptor<EvalGateDO> captor = ArgumentCaptor.forClass(EvalGateDO.class);
        verify(gateMapper).insert(captor.capture());
        assertThat(captor.getValue().getTenantId()).isEqualTo(1L);
        assertThat(captor.getValue().getMinPassRate()).isEqualByComparingTo("0.80");
        assertThat(captor.getValue().getMaxRegressed()).isZero();
        assertThat(captor.getValue().getEnabled()).isEqualTo(1);
        assertThat(ErrorCode.NOT_FOUND.getCode()).isNotZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void listVerdictsMapsRowsAndSplitsReasons() {
        EvalGateVerdictDO row = new EvalGateVerdictDO();
        row.setId(1L);
        row.setGateId(7L);
        row.setVerdict("FAIL");
        row.setReasons("原因一\n原因二");
        Page<EvalGateVerdictDO> page = new Page<>(1, 10);
        page.setRecords(List.of(row));
        page.setTotal(1);
        when(verdictMapper.selectPage(any(), any(Wrapper.class))).thenReturn(page);

        var result = service.listVerdicts(7L, 1, 10);

        assertThat(result.getList()).hasSize(1);
        assertThat(result.getList().get(0).getReasons()).containsExactly("原因一", "原因二");
        assertThat(result.getTotal()).isEqualTo(1);
    }
}
