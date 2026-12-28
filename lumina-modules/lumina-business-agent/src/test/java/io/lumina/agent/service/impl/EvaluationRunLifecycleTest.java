package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.api.dto.EvaluationRunDTO;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.engine.AgentExecutionEngine;
import io.lumina.agent.evaluation.model.ScoringMethod;
import io.lumina.agent.evaluation.scorer.ContainsScorer;
import io.lumina.agent.evaluation.scorer.ExactMatchScorer;
import io.lumina.agent.infrastructure.entity.AgentDO;
import io.lumina.agent.infrastructure.entity.EvalGateDO;
import io.lumina.agent.infrastructure.entity.EvalGateVerdictDO;
import io.lumina.agent.infrastructure.entity.EvaluationDatasetDO;
import io.lumina.agent.infrastructure.entity.EvaluationRegressionRuleDO;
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
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 评测运行记录的"测的是哪套配置"与删除语义
 *
 * <p>运行记录写下当时生效的模型（Agent 专属配置，没有则全局默认）与提示词（请求指定的，没有则该类型当前生效的）；
 * 删除一条运行记录时它的门禁结论跟着删、拿它当对比基线的结论断开引用，执行中的与被显式当作基线的拦下；
 * 删除数据集连同它的运行记录一起删，还被门禁 / 回归规则引用时拦下。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class EvaluationRunLifecycleTest {

    private EvaluationDatasetMapper datasetMapper;
    private EvaluationRunMapper runMapper;
    private AgentMapper agentMapper;
    private AgentExecutionEngine agentExecutionEngine;
    private PromptService promptService;
    private EvalGateMapper gateMapper;
    private EvalGateVerdictMapper verdictMapper;
    private EvaluationRegressionRuleMapper regressionRuleMapper;
    private LuminaAgentProperties agentProperties;
    private EvaluationServiceImpl service;

    @BeforeEach
    void setUp() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, EvalGateDO.class);
        TableInfoHelper.initTableInfo(assistant, EvalGateVerdictDO.class);
        TableInfoHelper.initTableInfo(assistant, EvaluationRunDO.class);
        TableInfoHelper.initTableInfo(assistant, EvaluationRegressionRuleDO.class);
        datasetMapper = Mockito.mock(EvaluationDatasetMapper.class);
        runMapper = Mockito.mock(EvaluationRunMapper.class);
        agentMapper = Mockito.mock(AgentMapper.class);
        agentExecutionEngine = Mockito.mock(AgentExecutionEngine.class);
        promptService = Mockito.mock(PromptService.class);
        gateMapper = Mockito.mock(EvalGateMapper.class);
        verdictMapper = Mockito.mock(EvalGateVerdictMapper.class);
        regressionRuleMapper = Mockito.mock(EvaluationRegressionRuleMapper.class);
        agentProperties = new LuminaAgentProperties();
        agentProperties.getLlm().setModel("global-model");
        agentProperties.getLlm().setType("openai");
        service = new EvaluationServiceImpl(datasetMapper, runMapper, agentMapper, agentExecutionEngine,
                List.of(new ExactMatchScorer(), new ContainsScorer()), Runnable::run, null, new ObjectMapper(),
                Mockito.mock(NotificationEventPublisher.class), Mockito.mock(PromptMapper.class), regressionRuleMapper,
                gateMapper, verdictMapper, agentProperties, promptService);
        BaseContext.setTenantId(1L);
        BaseContext.setUserId(10L);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    // ==================== 运行记录写下当时生效的模型与提示词 ====================

    @Test
    void aRunRecordsTheModelOfTheAgentAndThePromptInEffect() {
        AgentDO agent = agent("{\"modelType\":\"openai\",\"modelName\":\"gpt-own\",\"apiKey\":\"k\"}");
        PromptDO active = new PromptDO();
        active.setName("assistant");
        active.setVersion(3);
        when(promptService.getActive("assistant")).thenReturn(active);

        service.runEvaluation(1L, runDto(null, null));

        EvaluationRunDO run = insertedRun();
        assertThat(run.getModelName()).isEqualTo("gpt-own");
        assertThat(run.getProvider()).isEqualTo("openai");
        assertThat(run.getPromptName()).isEqualTo("assistant");
        assertThat(run.getPromptVersion()).isEqualTo(3);
        verify(agentExecutionEngine).executeSync(any(), any(), any(), any());
    }

    @Test
    void aRunOnAnAgentWithoutItsOwnModelRecordsTheGlobalDefault() {
        // 没有专属配置、或专属配置里没写模型名：运行时用的是全局默认模型，记录里也要是它（不是空、也不是字符串 "null"）
        agent("");
        service.runEvaluation(1L, runDto(null, null));
        EvaluationRunDO inherited = insertedRun();
        assertThat(inherited.getModelName()).isEqualTo("global-model");
        assertThat(inherited.getProvider()).isEqualTo("openai");

        agent("{\"modelType\":\"openai\"}");
        Mockito.reset(runMapper);
        service.runEvaluation(1L, runDto(null, null));
        assertThat(insertedRun().getModelName()).isEqualTo("global-model");
    }

    @Test
    void aPromptNamedInTheRequestIsRecordedAsIs() {
        agent("");

        service.runEvaluation(1L, runDto("custom-prompt", 2));

        EvaluationRunDO run = insertedRun();
        assertThat(run.getPromptName()).isEqualTo("custom-prompt");
        assertThat(run.getPromptVersion()).isEqualTo(2);
        verify(promptService, never()).getActive(any());
    }

    @Test
    void theAsyncPlaceholderAlreadyCarriesTheModelAndThePrompt() {
        // 异步评测先落一条 RUNNING 占位再执行：轮询方与进程中断时的对账都要能从占位行看出测的是哪套配置
        Executor later = Mockito.mock(Executor.class);
        EvaluationServiceImpl async = new EvaluationServiceImpl(datasetMapper, runMapper, agentMapper,
                agentExecutionEngine, List.of(new ExactMatchScorer(), new ContainsScorer()), later, null,
                new ObjectMapper(), Mockito.mock(NotificationEventPublisher.class), Mockito.mock(PromptMapper.class),
                regressionRuleMapper, gateMapper, verdictMapper, agentProperties, promptService);
        AgentDO agent = agent("{\"modelType\":\"openai\",\"modelName\":\"gpt-own\"}");
        when(agentMapper.selectById(agent.getAgentId())).thenReturn(agent);
        PromptDO active = new PromptDO();
        active.setName("assistant");
        active.setVersion(5);
        when(promptService.getActive("assistant")).thenReturn(active);

        async.runEvaluationAsync(1L, runDto(null, null));

        EvaluationRunDO placeholder = insertedRun();
        assertThat(placeholder.getStatus()).isEqualTo("RUNNING");
        assertThat(placeholder.getModelName()).isEqualTo("gpt-own");
        assertThat(placeholder.getPromptName()).isEqualTo("assistant");
        assertThat(placeholder.getPromptVersion()).isEqualTo(5);
    }

    // ==================== 删除运行记录 ====================

    @Test
    @SuppressWarnings("unchecked")
    void deletingARunRemovesItsVerdictsAndUnhooksItAsABaseline() {
        when(runMapper.selectById(55L)).thenReturn(run(55L, 1L, "COMPLETED"));

        service.deleteRun(55L);

        ArgumentCaptor<LambdaQueryWrapper<EvalGateVerdictDO>> verdictDelete = verdictDeleteCaptor();
        verify(verdictMapper).delete(verdictDelete.capture());
        assertThat(verdictDelete.getValue().getSqlSegment()).contains("run_id");
        assertThat(params(verdictDelete.getValue())).containsExactly(55L);

        ArgumentCaptor<LambdaUpdateWrapper<EvalGateVerdictDO>> unhook = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);        verify(verdictMapper).update(isNull(), unhook.capture());
        assertThat(unhook.getValue().getSqlSet()).contains("baseline_run_id");
        assertThat(unhook.getValue().getSqlSegment()).contains("baseline_run_id");
        assertThat(unhook.getValue().getParamNameValuePairs().values()).contains(55L);

        ArgumentCaptor<LambdaQueryWrapper<EvaluationRunDO>> runDelete = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(runMapper).delete(runDelete.capture());
        assertThat(params(runDelete.getValue())).containsExactly(55L);
    }

    @Test
    void aRunningRunIsNotDeleted() {
        when(runMapper.selectById(55L)).thenReturn(run(55L, 1L, "RUNNING"));

        assertThatThrownBy(() -> service.deleteRun(55L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("正在执行");
        verify(runMapper, never()).delete(any(Wrapper.class));
        verify(verdictMapper, never()).delete(any(Wrapper.class));
    }

    @Test
    void aRunAGateUsesAsItsBaselineIsNotDeleted() {
        when(runMapper.selectById(55L)).thenReturn(run(55L, 1L, "COMPLETED"));
        EvalGateDO gate = new EvalGateDO();
        gate.setName("发布门禁");
        when(gateMapper.selectList(any(Wrapper.class))).thenReturn(List.of(gate));

        assertThatThrownBy(() -> service.deleteRun(55L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("发布门禁").hasMessageContaining("#55");
        verify(runMapper, never()).delete(any(Wrapper.class));
    }

    @Test
    void aRunARegressionRuleUsesAsItsBaselineIsNotDeleted() {
        when(runMapper.selectById(55L)).thenReturn(run(55L, 1L, "COMPLETED"));
        EvaluationRegressionRuleDO rule = new EvaluationRegressionRuleDO();
        rule.setName("夜间回归");
        when(regressionRuleMapper.selectList(any(Wrapper.class))).thenReturn(List.of(rule));

        assertThatThrownBy(() -> service.deleteRun(55L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("夜间回归");
        verify(runMapper, never()).delete(any(Wrapper.class));
    }

    @Test
    void aRunOfAnotherTenantCannotBeDeleted() {
        when(runMapper.selectById(55L)).thenReturn(run(55L, 2L, "COMPLETED"));

        assertThatThrownBy(() -> service.deleteRun(55L)).isInstanceOf(BusinessException.class);
        verify(runMapper, never()).delete(any(Wrapper.class));
    }

    // ==================== 删除数据集 ====================

    @Test
    void deletingADatasetRemovesItsRunsWithTheirVerdicts() {
        datasetOfThisTenant();
        when(runMapper.selectList(any(Wrapper.class))).thenReturn(List.of(
                run(55L, 1L, "COMPLETED"), run(56L, 1L, "FAILED")));

        service.deleteDataset(1L);

        ArgumentCaptor<LambdaQueryWrapper<EvalGateVerdictDO>> verdictDelete = verdictDeleteCaptor();
        verify(verdictMapper).delete(verdictDelete.capture());
        assertThat(params(verdictDelete.getValue())).containsExactlyInAnyOrder(55L, 56L);
        ArgumentCaptor<LambdaQueryWrapper<EvaluationRunDO>> runDelete = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(runMapper).delete(runDelete.capture());
        assertThat(params(runDelete.getValue())).containsExactlyInAnyOrder(55L, 56L);
        verify(datasetMapper).deleteById(1L);
    }

    @Test
    void aDatasetStillReferencedByAGateOrARegressionRuleIsNotDeleted() {
        datasetOfThisTenant();
        EvalGateDO gate = new EvalGateDO();
        gate.setName("发布门禁");
        when(gateMapper.selectList(any(Wrapper.class))).thenReturn(List.of(gate));

        assertThatThrownBy(() -> service.deleteDataset(1L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("发布门禁");
        verify(datasetMapper, never()).deleteById(any(Long.class));
        verify(runMapper, never()).delete(any(Wrapper.class));

        Mockito.reset(gateMapper);
        EvaluationRegressionRuleDO rule = new EvaluationRegressionRuleDO();
        rule.setName("夜间回归");
        when(regressionRuleMapper.selectList(any(Wrapper.class))).thenReturn(List.of(rule));

        assertThatThrownBy(() -> service.deleteDataset(1L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("夜间回归");
        verify(datasetMapper, never()).deleteById(any(Long.class));
    }

    @Test
    void aDatasetWithARunStillExecutingIsNotDeleted() {
        datasetOfThisTenant();
        when(runMapper.selectList(any(Wrapper.class))).thenReturn(List.of(
                run(55L, 1L, "COMPLETED"), run(56L, 1L, "RUNNING")));

        assertThatThrownBy(() -> service.deleteDataset(1L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("#56");
        verify(datasetMapper, never()).deleteById(any(Long.class));
        verify(runMapper, never()).delete(any(Wrapper.class));
        verify(verdictMapper, never()).delete(any(Wrapper.class));
    }

    // ==================== helpers ====================

    private void datasetOfThisTenant() {
        EvaluationDatasetDO dataset = new EvaluationDatasetDO();
        dataset.setId(1L);
        dataset.setTenantId(1L);
        dataset.setIsDeleted(0);
        when(datasetMapper.selectById(1L)).thenReturn(dataset);
    }

    private AgentDO agent(String llmConfig) {
        AgentDO agent = new AgentDO();
        agent.setAgentId(2L);
        agent.setAgentType("Assistant");
        agent.setTenantId(1L);
        agent.setLlmConfig(llmConfig);
        EvaluationDatasetDO dataset = new EvaluationDatasetDO();
        dataset.setId(1L);
        dataset.setName("基础评估");
        dataset.setTenantId(1L);
        dataset.setIsDeleted(0);
        dataset.setCasesYaml("cases:\n  - id: c1\n    input: hello\n    expected: Lumina\n");
        when(datasetMapper.selectById(1L)).thenReturn(dataset);
        when(agentMapper.selectById(2L)).thenReturn(agent);
        when(agentExecutionEngine.executeSync(any(), any(), any(), any()))
                .thenReturn(ExecuteResult.success("Lumina response"));
        return agent;
    }

    private static EvaluationRunDTO runDto(String promptName, Integer promptVersion) {
        EvaluationRunDTO dto = new EvaluationRunDTO();
        dto.setAgentId(2L);
        dto.setScoringMethod(ScoringMethod.CONTAINS);
        dto.setThreshold(0.7);
        dto.setPromptName(promptName);
        dto.setPromptVersion(promptVersion);
        return dto;
    }

    private EvaluationRunDO insertedRun() {
        ArgumentCaptor<EvaluationRunDO> captor = ArgumentCaptor.forClass(EvaluationRunDO.class);
        verify(runMapper).insert(captor.capture());
        return captor.getValue();
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<LambdaQueryWrapper<EvalGateVerdictDO>> verdictDeleteCaptor() {
        return ArgumentCaptor.forClass(LambdaQueryWrapper.class);
    }

    /** 包装器里登记的参数值。条件片段是懒生成的——先取一次 SQL 片段，参数才会登记进来 */
    private static List<Object> params(Wrapper<?> wrapper) {
        assertThat(wrapper.getSqlSegment()).isNotEmpty();
        return new ArrayList<>(((AbstractWrapper<?, ?, ?>) wrapper).getParamNameValuePairs().values());
    }

    private static EvaluationRunDO run(long id, long tenantId, String status) {
        EvaluationRunDO run = new EvaluationRunDO();
        run.setId(id);
        run.setDatasetId(1L);
        run.setTenantId(tenantId);
        run.setStatus(status);
        return run;
    }
}
