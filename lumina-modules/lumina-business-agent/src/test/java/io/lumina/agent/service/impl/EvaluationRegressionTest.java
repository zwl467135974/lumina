package io.lumina.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.api.dto.EvaluationRunDTO;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.engine.AgentExecutionEngine;
import io.lumina.agent.evaluation.scorer.ContainsScorer;
import io.lumina.agent.evaluation.scorer.ExactMatchScorer;
import io.lumina.agent.infrastructure.entity.AgentDO;
import io.lumina.agent.infrastructure.entity.EvaluationDatasetDO;
import io.lumina.agent.infrastructure.entity.EvaluationRunDO;
import io.lumina.agent.infrastructure.entity.PromptDO;
import io.lumina.agent.infrastructure.mapper.AgentMapper;
import io.lumina.agent.infrastructure.mapper.EvalGateMapper;
import io.lumina.agent.infrastructure.mapper.EvalGateVerdictMapper;
import io.lumina.agent.infrastructure.mapper.EvaluationDatasetMapper;
import io.lumina.agent.infrastructure.mapper.EvaluationRegressionRuleMapper;
import io.lumina.agent.infrastructure.mapper.EvaluationRunMapper;
import io.lumina.agent.infrastructure.mapper.PromptMapper;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.service.PromptService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.exception.BusinessException;
import io.lumina.notification.event.NotificationEventPublisher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 评估回归功能单元测试
 *
 * <p>验证 markBaseline（基线标记）、comparePromptVersions（版本对比）。
 *
 * @author Lumina Team
 * @since 3.3.0
 */
@ExtendWith(MockitoExtension.class)
class EvaluationRegressionTest {

    @Mock
    private EvaluationDatasetMapper datasetMapper;
    @Mock
    private EvaluationRunMapper runMapper;
    @Mock
    private AgentMapper agentMapper;
    @Mock
    private AgentExecutionEngine agentExecutionEngine;
    @Mock
    private PromptMapper promptMapper;
    @Mock
    private NotificationEventPublisher notificationEventPublisher;
    @Mock
    private EvaluationRegressionRuleMapper regressionRuleMapper;
    @Mock
    private EvalGateMapper gateMapper;
    @Mock
    private EvalGateVerdictMapper verdictMapper;
    @Mock
    private LuminaAgentProperties agentProperties;
    @Mock
    private PromptService promptService;

    private EvaluationServiceImpl service;

    @BeforeEach
    void setUp() {
        BaseContext.setTenantId(1L);
        BaseContext.setUserId(10L);
        java.util.concurrent.Executor directExecutor = Runnable::run;
        service = new EvaluationServiceImpl(datasetMapper, runMapper, agentMapper, agentExecutionEngine,
                List.of(new ExactMatchScorer(), new ContainsScorer()), directExecutor, null, new ObjectMapper(),
                notificationEventPublisher, promptMapper, regressionRuleMapper,
                gateMapper, verdictMapper, agentProperties, promptService);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    @Test
    void markBaselineSetsFlagAndClearsOthers() {
        EvaluationRunDO run = new EvaluationRunDO();
        run.setId(5L);
        run.setDatasetId(10L);
        run.setIsBaseline(0);
        when(runMapper.selectById(5L)).thenReturn(run);

        service.markBaseline(5L);

        // 验证清除旧基线
        verify(runMapper).update(any(EvaluationRunDO.class), any());
        // 验证标记新基线
        ArgumentCaptor<EvaluationRunDO> captor = ArgumentCaptor.forClass(EvaluationRunDO.class);
        verify(runMapper).updateById(captor.capture());
        assertThat(captor.getValue().getIsBaseline()).isEqualTo(1);
    }

    @Test
    void markBaselineThrowsWhenRunNotFound() {
        when(runMapper.selectById(999L)).thenReturn(null);

        assertThatThrownBy(() -> service.markBaseline(999L))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void comparePromptVersionsReturnsDiff() {
        PromptDO v1 = new PromptDO();
        v1.setName("test-prompt");
        v1.setVersion(1);
        v1.setContent("line 1\nline 2\nline 3");

        PromptDO v2 = new PromptDO();
        v2.setName("test-prompt");
        v2.setVersion(2);
        v2.setContent("line 1\nline 2 modified\nline 3\nline 4");

        when(promptMapper.selectOne(any())).thenReturn(v1, v2);

        var result = service.comparePromptVersions("test-prompt", 1, 2);

        assertThat(result).containsKey("diffLines");
        assertThat(result).containsKey("totalChanges");
        @SuppressWarnings("unchecked")
        List<?> diffLines = (List<?>) result.get("diffLines");
        // line 2 改了（MODIFIED），line 4 加了（ADDED）
        assertThat(diffLines).hasSizeGreaterThanOrEqualTo(1);
        assertThat((int) result.get("totalChanges")).isGreaterThanOrEqualTo(1);
    }

    @Test
    void comparePromptVersionsThrowsWhenVersionMissing() {
        when(promptMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.comparePromptVersions("missing", 1, 2))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void compareIdenticalVersionsReturnsEmptyDiff() {
        PromptDO v1 = new PromptDO();
        v1.setName("test-prompt");
        v1.setVersion(1);
        v1.setContent("same\ncontent\nhere");

        PromptDO v2 = new PromptDO();
        v2.setName("test-prompt");
        v2.setVersion(2);
        v2.setContent("same\ncontent\nhere");

        when(promptMapper.selectOne(any())).thenReturn(v1, v2);

    var result = service.comparePromptVersions("test-prompt", 1, 2);
        assertThat((int) result.get("totalChanges")).isEqualTo(0);
    }

    // ==================== 批量回归：回归判定与 run 选择（D3 修复） ====================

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
    void regressionThresholdIsFivePercentagePoints() {
        // passRate 是 0..1 的比例：降 4 个百分点不算回归，降 10 个百分点算，按通过用例数的减少量计
        assertThat(EvaluationServiceImpl.compareRegressed(run(1, 0.70, 7, 10), run(2, 0.66, 6, 10))).isZero();
        assertThat(EvaluationServiceImpl.compareRegressed(run(1, 0.80, 8, 10), run(2, 0.70, 7, 10))).isEqualTo(1);
        assertThat(EvaluationServiceImpl.compareRegressed(run(1, 1.00, 2, 2), run(2, 0.50, 1, 2))).isEqualTo(1);
    }

    @Test
    void batchRegressionUsesTheCreatedRunAndCountsRegressionsAgainstTheExplicitBaseline() {
        EvaluationDatasetDO dataset = new EvaluationDatasetDO();
        dataset.setId(1L);
        dataset.setName("回归集");
        dataset.setTenantId(1L);
        dataset.setIsDeleted(0);
        // 两个用例：一个通过（hello → Lumina），一个失败（other → impossible）
        dataset.setCasesYaml("cases:\n"
                + "  - id: c1\n"
                + "    input: hello\n"
                + "    expected: Lumina\n"
                + "  - id: c2\n"
                + "    input: other\n"
                + "    expected: impossible\n");
        when(datasetMapper.selectById(1L)).thenReturn(dataset);

        AgentDO agent = new AgentDO();
        agent.setAgentId(2L);
        agent.setAgentType("assistant");
        agent.setTenantId(1L);
        when(agentMapper.selectById(2L)).thenReturn(agent);
        when(agentExecutionEngine.executeSync(eq("assistant"), anyString(), any(), isNull()))
                .thenReturn(ExecuteResult.success("Lumina response"));

        // 新插入的 run 拿到 id 55（runEvaluation 返回它），本次通过率 0.50（1/2）
        when(runMapper.insert(any(EvaluationRunDO.class))).thenAnswer(inv -> {
            ((EvaluationRunDO) inv.getArgument(0)).setId(55L);
            return 1;
        });
        EvaluationRunDO current = run(55, 0.50, 1, 2);
        EvaluationRunDO baseline = run(100, 1.00, 2, 2);
        when(runMapper.selectById(55L)).thenReturn(current);
        when(runMapper.selectById(100L)).thenReturn(baseline);

        io.lumina.agent.api.dto.BatchRegressionDTO dto = new io.lumina.agent.api.dto.BatchRegressionDTO();
        dto.setDatasetIds(List.of(1L));
        dto.setAgentId(2L);
        dto.setScoringMethod(io.lumina.agent.evaluation.model.ScoringMethod.CONTAINS);
        dto.setThreshold(0.7);
        dto.setBaselineRunId(100L);

        var report = service.runBatchRegression(dto);

        assertThat(report.get("totalRegressedCases")).isEqualTo(1);
        assertThat(report.get("pass")).isEqualTo(false);
        @SuppressWarnings("unchecked")
        var dsResults = (List<java.util.Map<String, Object>>) report.get("datasetResults");
        assertThat(dsResults.get(0).get("runId")).isEqualTo(55L);
        assertThat(dsResults.get(0).get("baselineRunId")).isEqualTo(100L);
        assertThat(dsResults.get(0).get("regressed")).isEqualTo(1);
        // 不再按 createTime 猜最新一条 run
        verify(runMapper, never()).selectOne(any());
    }

    @Test
    void batchRegressionFallsBackToTheDatasetBaselineRun() {
        EvaluationDatasetDO dataset = new EvaluationDatasetDO();
        dataset.setId(1L);
        dataset.setName("回归集");
        dataset.setTenantId(1L);
        dataset.setIsDeleted(0);
        dataset.setCasesYaml("cases:\n"
                + "  - id: c1\n"
                + "    input: hello\n"
                + "    expected: Lumina\n");
        when(datasetMapper.selectById(1L)).thenReturn(dataset);

        AgentDO agent = new AgentDO();
        agent.setAgentId(2L);
        agent.setAgentType("assistant");
        agent.setTenantId(1L);
        when(agentMapper.selectById(2L)).thenReturn(agent);
        when(agentExecutionEngine.executeSync(eq("assistant"), anyString(), any(), isNull()))
                .thenReturn(ExecuteResult.success("Lumina response"));
        when(runMapper.insert(any(EvaluationRunDO.class))).thenAnswer(inv -> {
            ((EvaluationRunDO) inv.getArgument(0)).setId(60L);
            return 1;
        });
        when(runMapper.selectById(60L)).thenReturn(run(60, 1.00, 1, 1));
        // 数据集当前标记的基线 run（is_baseline = 1）：通过率 0.50，1/2（没有启用的回归规则 → selectList 默认空）
        when(runMapper.selectList(any())).thenReturn(List.of(run(200, 0.50, 1, 2)));
        when(runMapper.selectById(200L)).thenReturn(run(200, 0.50, 1, 2));

        io.lumina.agent.api.dto.BatchRegressionDTO dto = new io.lumina.agent.api.dto.BatchRegressionDTO();
        dto.setDatasetIds(List.of(1L));
        dto.setAgentId(2L);
        dto.setScoringMethod(io.lumina.agent.evaluation.model.ScoringMethod.CONTAINS);
        dto.setThreshold(0.7);

        var report = service.runBatchRegression(dto);

        // 当前 1/1 通过、基线 1/2 通过：通过率上升，不算回归
        assertThat(report.get("totalRegressedCases")).isEqualTo(0);
        assertThat(report.get("pass")).isEqualTo(true);
        @SuppressWarnings("unchecked")
        var dsResults = (List<java.util.Map<String, Object>>) report.get("datasetResults");
        assertThat(dsResults.get(0).get("baselineRunId")).isEqualTo(200L);
    }

    @Test
    void runReportOfAFailedRunReturnsNoCaseResultsInsteadOfThrowing() {
        EvaluationRunDO failed = new EvaluationRunDO();
        failed.setId(9L);
        failed.setTenantId(1L);
        failed.setStatus("FAILED");
        failed.setScoringMethod("EXACT_MATCH");
        failed.setResultsJson("{\"error\":\"boom\"}");
        when(runMapper.selectById(9L)).thenReturn(failed);

        var report = service.getRunReport(9L);

        assertThat(report.getResults()).isEmpty();
        assertThat(report.getPassRate()).isZero();
    }
}
