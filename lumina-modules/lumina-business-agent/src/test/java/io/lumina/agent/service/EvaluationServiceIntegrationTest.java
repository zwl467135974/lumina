package io.lumina.agent.service;

import io.lumina.agent.BaseIntegrationTest;
import io.lumina.agent.api.dto.EvaluationDatasetDTO;
import io.lumina.agent.evaluation.model.EvaluationDataset;
import io.lumina.agent.infrastructure.entity.EvalGateDO;
import io.lumina.agent.infrastructure.entity.EvalGateVerdictDO;
import io.lumina.agent.infrastructure.entity.EvaluationRunDO;
import io.lumina.agent.infrastructure.mapper.EvalGateMapper;
import io.lumina.agent.infrastructure.mapper.EvalGateVerdictMapper;
import io.lumina.agent.infrastructure.mapper.EvaluationRunMapper;
import io.lumina.common.core.BaseContext;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * EvaluationService 集成测试（数据集 CRUD 与运行记录的删除，排除 runEvaluation*）
 *
 * <p>验证数据集创建(YAML 解析)、查询、删除、租户隔离；删除运行记录 / 数据集时结论表的级联与租户过滤。
 *
 * @author Lumina Team
 * @since 3.1.0
 */
@Transactional
class EvaluationServiceIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private EvaluationService evaluationService;

    @Autowired
    private EvaluationRunMapper runMapper;

    @Autowired
    private EvalGateVerdictMapper verdictMapper;

    @Autowired
    private EvalGateMapper gateMapper;

    private static final Long TENANT_A = 9601L;
    private static final Long TENANT_B = 9602L;

    private static final String VALID_YAML = """
            - input: "你好"
              expected: "你好，有什么可以帮你的吗？"
            - input: "今天天气怎么样"
              expected: "今天天气晴朗"
            """;

    @BeforeEach
    void setUp() {
        BaseContext.setTenantId(TENANT_A);
        BaseContext.setUserId(TENANT_A);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    @Test
    void createDatasetParsesYaml() {
        EvaluationDataset ds = evaluationService.createDataset(buildDto("测试数据集", VALID_YAML));

        assertThat(ds.getId()).isNotNull();
        assertThat(ds.getName()).isEqualTo("测试数据集");
        assertThat(ds.getCases()).hasSize(2);
    }

    @Test
    void getDatasetSuccess() {
        EvaluationDataset created = evaluationService.createDataset(buildDto("查询数据集", VALID_YAML));
        EvaluationDataset found = evaluationService.getDataset(created.getId());

        assertThat(found.getName()).isEqualTo("查询数据集");
    }

    @Test
    void listDatasetsReturnsCurrentTenant() {
        evaluationService.createDataset(buildDto("数据集A1", VALID_YAML));

        BaseContext.setTenantId(TENANT_B);
        evaluationService.createDataset(buildDto("数据集B1", VALID_YAML));

        BaseContext.setTenantId(TENANT_A);
        List<EvaluationDataset> list = evaluationService.listDatasets(null);
        assertThat(list).allSatisfy(ds -> assertThat(ds.getTenantId()).isEqualTo(TENANT_A));
    }

    @Test
    void deleteDatasetSuccess() {
        EvaluationDataset created = evaluationService.createDataset(buildDto("删除数据集", VALID_YAML));
        evaluationService.deleteDataset(created.getId());

        // 删除后查询应抛异常（软删除后不可见）
        assertThatThrownBy(() -> evaluationService.getDataset(created.getId()))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void crossTenantDeleteThrows() {
        BaseContext.setTenantId(TENANT_A);
        EvaluationDataset created = evaluationService.createDataset(buildDto("租户A数据集", VALID_YAML));

        BaseContext.setTenantId(TENANT_B);
        assertThatThrownBy(() -> evaluationService.deleteDataset(created.getId()))
                .isInstanceOf(BusinessException.class);
    }

    // ==================== 运行记录的删除（真库：结论表的 IN / SET NULL / 租户过滤都要落成合法 SQL） ====================

    @Test
    void deletingARunRemovesItsVerdictsUnhooksBaselinesAndLeavesOtherTenantsRowsAlone() {
        EvaluationDataset created = evaluationService.createDataset(buildDto("删除运行记录", VALID_YAML));
        EvaluationRunDO run = insertRun(TENANT_A, created.getId());
        EvalGateVerdictDO produced = insertVerdict(TENANT_A, run.getId(), null);
        EvalGateVerdictDO compared = insertVerdict(TENANT_A, 990002L, run.getId());
        EvalGateVerdictDO foreign = insertVerdict(TENANT_B, run.getId(), null);

        evaluationService.deleteRun(run.getId());

        assertThat(runMapper.selectById(run.getId())).isNull();
        assertThat(verdictMapper.selectById(produced.getId())).isNull();
        EvalGateVerdictDO kept = verdictMapper.selectById(compared.getId());
        assertThat(kept).isNotNull();
        assertThat(kept.getBaselineRunId()).isNull();
        BaseContext.setTenantId(TENANT_B);
        assertThat(verdictMapper.selectById(foreign.getId())).isNotNull();
    }

    @Test
    void deletingADatasetRemovesItsRunsOfThisTenantOnly() {
        EvaluationDataset created = evaluationService.createDataset(buildDto("连带删除", VALID_YAML));
        EvaluationRunDO own = insertRun(TENANT_A, created.getId());
        EvaluationRunDO foreign = insertRun(TENANT_B, created.getId());

        evaluationService.deleteDataset(created.getId());

        assertThat(runMapper.selectById(own.getId())).isNull();
        BaseContext.setTenantId(TENANT_B);
        assertThat(runMapper.selectById(foreign.getId())).isNotNull();
    }

    @Test
    void aRunAGateUsesAsBaselineStaysPut() {
        EvaluationDataset created = evaluationService.createDataset(buildDto("基线保护", VALID_YAML));
        EvaluationRunDO run = insertRun(TENANT_A, created.getId());
        EvalGateDO gate = new EvalGateDO();
        gate.setTenantId(TENANT_A);
        gate.setName("发布门禁");
        gate.setDatasetId(created.getId());
        gate.setAgentId(990003L);
        gate.setScoringMethod("CONTAINS");
        gate.setThresholdValue(java.math.BigDecimal.valueOf(0.70));
        gate.setMinPassRate(java.math.BigDecimal.valueOf(0.80));
        gate.setMaxRegressed(0);
        gate.setBaselineRunId(run.getId());
        gate.setEnabled(1);
        gate.setIsDeleted(0);
        gateMapper.insert(gate);

        assertThatThrownBy(() -> evaluationService.deleteRun(run.getId()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("发布门禁");
        assertThat(runMapper.selectById(run.getId())).isNotNull();

        // 引用数据集的门禁同样拦下数据集的删除
        assertThatThrownBy(() -> evaluationService.deleteDataset(created.getId()))
                .isInstanceOf(BusinessException.class).hasMessageContaining("发布门禁");
        assertThat(runMapper.selectById(run.getId())).isNotNull();
    }

    private EvaluationRunDO insertRun(Long tenantId, Long datasetId) {
        EvaluationRunDO run = new EvaluationRunDO();
        run.setTenantId(tenantId);
        run.setDatasetId(datasetId);
        run.setDatasetName("集成测试");
        run.setScoringMethod("CONTAINS");
        run.setStatus("COMPLETED");
        run.setTotalCases(1);
        run.setPassedCases(1);
        run.setPassRate(java.math.BigDecimal.ONE);
        run.setAvgScore(java.math.BigDecimal.ONE);
        runMapper.insert(run);
        return run;
    }

    private EvalGateVerdictDO insertVerdict(Long tenantId, Long runId, Long baselineRunId) {
        EvalGateVerdictDO verdict = new EvalGateVerdictDO();
        verdict.setTenantId(tenantId);
        verdict.setGateId(990001L);
        verdict.setGateName("集成测试门禁");
        verdict.setRunId(runId);
        verdict.setBaselineRunId(baselineRunId);
        verdict.setVerdict("PASS");
        verdict.setRegressedCases(0);
        verdict.setTriggerSource("MANUAL");
        verdictMapper.insert(verdict);
        return verdict;
    }

    private EvaluationDatasetDTO buildDto(String name, String yaml) {
        EvaluationDatasetDTO dto = new EvaluationDatasetDTO();
        dto.setName(name);
        dto.setDescription("集成测试数据集");
        dto.setAgentType("ReAct");
        dto.setCasesYaml(yaml);
        return dto;
    }
}
