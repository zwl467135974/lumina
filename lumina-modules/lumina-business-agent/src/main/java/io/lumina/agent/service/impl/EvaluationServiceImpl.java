package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.lumina.agent.api.dto.EvaluationDatasetDTO;
import io.lumina.agent.api.dto.EvaluationRunDTO;
import io.lumina.agent.api.dto.BatchRegressionDTO;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.engine.AgentExecutionEngine;
import io.lumina.agent.evaluation.model.CaseResult;
import io.lumina.agent.evaluation.model.EvaluationDataset;
import io.lumina.agent.evaluation.model.RunReport;
import io.lumina.agent.evaluation.model.ScoringMethod;
import io.lumina.agent.evaluation.model.TestCase;
import io.lumina.agent.evaluation.scorer.EvaluationScorer;
import io.lumina.agent.evaluation.scorer.ScoreResult;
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
import io.lumina.agent.infrastructure.mapper.EvaluationRunMapper;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.service.EvaluationService;
import io.lumina.agent.service.PromptService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.notification.event.NotificationEvent;
import io.lumina.notification.event.NotificationEventPublisher;
import io.lumina.notification.service.WebhookSender;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.concurrent.Executor;

/**
 * Agent 评估服务实现
 *
 * @author Lumina Team
 * @since 2.0.0
 */
@Slf4j
@Service
public class EvaluationServiceImpl implements EvaluationService {

    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final EvaluationDatasetMapper datasetMapper;
    private final EvaluationRunMapper runMapper;
    private final AgentMapper agentMapper;
    private final AgentExecutionEngine agentExecutionEngine;
    private final Map<ScoringMethod, EvaluationScorer> scorerMap;
    private final ObjectMapper jsonMapper;
    private final ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory());
    private final Executor evaluationExecutor;

    private final io.lumina.agent.security.OutputSanitizer outputSanitizer;
    private final NotificationEventPublisher notificationEventPublisher;
    private final io.lumina.agent.infrastructure.mapper.PromptMapper promptMapper;
    private final io.lumina.agent.infrastructure.mapper.EvaluationRegressionRuleMapper regressionRuleMapper;
    /** 删除评测记录时要看它是不是门禁 / 回归规则的基线，并清掉由它产生的门禁结论 */
    private final EvalGateMapper gateMapper;
    private final EvalGateVerdictMapper verdictMapper;
    /** 全局默认模型：被测 Agent 没有专属模型配置时，运行记录上记它 */
    private final LuminaAgentProperties agentProperties;
    private final PromptService promptService;

    /**
     * 回归告警 webhook 发送器（notification 模块提供，直连 alert_webhook 统一出口）
     */
    @Autowired(required = false)
    private WebhookSender webhookSender;

    /**
     * 构建被测 Agent 的完整执行配置（DB 生效 Prompt / LLM / 工具 / 知识库）；单测里未注入时退回精简配置
     */
    @Autowired(required = false)
    private io.lumina.agent.service.AgentService agentService;

    public EvaluationServiceImpl(EvaluationDatasetMapper datasetMapper,
                                 EvaluationRunMapper runMapper,
                                 AgentMapper agentMapper,
                                 AgentExecutionEngine agentExecutionEngine,
                                 List<EvaluationScorer> scorers,
                                 @org.springframework.beans.factory.annotation.Qualifier("agentTaskExecutor") Executor evaluationExecutor,
                                 io.lumina.agent.security.OutputSanitizer outputSanitizer,
                                 ObjectMapper jsonMapper,
                                 NotificationEventPublisher notificationEventPublisher,
                                 io.lumina.agent.infrastructure.mapper.PromptMapper promptMapper,
                                 io.lumina.agent.infrastructure.mapper.EvaluationRegressionRuleMapper regressionRuleMapper,
                                 EvalGateMapper gateMapper,
                                 EvalGateVerdictMapper verdictMapper,
                                 LuminaAgentProperties agentProperties,
                                 PromptService promptService) {
        this.datasetMapper = datasetMapper;
        this.runMapper = runMapper;
        this.agentMapper = agentMapper;
        this.agentExecutionEngine = agentExecutionEngine;
        this.scorerMap = scorers.stream().collect(Collectors.toMap(EvaluationScorer::getMethod, Function.identity()));
        this.evaluationExecutor = evaluationExecutor;
        this.outputSanitizer = outputSanitizer;
        this.jsonMapper = jsonMapper;
        this.notificationEventPublisher = notificationEventPublisher;
        this.promptMapper = promptMapper;
        this.regressionRuleMapper = regressionRuleMapper;
        this.gateMapper = gateMapper;
        this.verdictMapper = verdictMapper;
        this.agentProperties = agentProperties;
        this.promptService = promptService;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EvaluationDataset createDataset(EvaluationDatasetDTO dto) {
        List<TestCase> cases = parseCases(dto.getCasesYaml());
        if (cases.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        EvaluationDatasetDO dataset = new EvaluationDatasetDO();
        dataset.setName(dto.getName());
        dataset.setDescription(dto.getDescription());
        dataset.setAgentType(dto.getAgentType());
        dataset.setCasesYaml(dto.getCasesYaml());
        dataset.setCaseCount(cases.size());
        dataset.setTenantId(currentTenantId());
        dataset.setCreateBy(BaseContext.getUserId());
        dataset.setIsDeleted(0);
        datasetMapper.insert(dataset);
        return toDataset(dataset, cases);
    }

    @Override
    public EvaluationDataset getDataset(Long id) {
        EvaluationDatasetDO dataset = getDatasetDO(id);
        return toDataset(dataset, parseCases(dataset.getCasesYaml()));
    }

    @Override
    public List<EvaluationDataset> listDatasets(String name) {
        LambdaQueryWrapper<EvaluationDatasetDO> wrapper = new LambdaQueryWrapper<EvaluationDatasetDO>()
                .eq(EvaluationDatasetDO::getTenantId, currentTenantId())
                .eq(EvaluationDatasetDO::getIsDeleted, 0)
                .orderByDesc(EvaluationDatasetDO::getCreateTime);
        if (StringUtils.hasText(name)) {
            wrapper.like(EvaluationDatasetDO::getName, name);
        }
        return datasetMapper.selectList(wrapper).stream()
                .map(dataset -> toDataset(dataset, parseCases(dataset.getCasesYaml())))
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteDataset(Long id) {
        getDatasetDO(id);
        // 引用它的门禁 / 回归规则要先删：留着会指向一个已删除的数据集
        List<String> referrers = datasetReferrers(id);
        if (!referrers.isEmpty()) {
            throw new BusinessException(ErrorCode.CONFLICT, "数据集还在被使用，先删除引用它的规则: " + String.join("、", referrers));
        }
        // 它的评测记录一并删掉，不留孤儿（其中被别处当作基线的记录会拦下整次删除）
        deleteRuns(runMapper.selectList(new LambdaQueryWrapper<EvaluationRunDO>()
                .eq(EvaluationRunDO::getDatasetId, id)));
        datasetMapper.deleteById(id);
        log.info("评估数据集已删除（连同它的评测记录）: id={}, by={}", id, BaseContext.getUserId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteRun(Long runId) {
        deleteRuns(List.of(requireRun(runId)));
        log.info("评估运行记录已删除: runId={}, by={}", runId, BaseContext.getUserId());
    }

    /**
     * 删一组评测记录（删除数据集时是它的全部记录）。执行中的先拦下；被门禁 / 回归规则显式当作基线的也拦下——
     * 基线是配置，删掉记录会让门禁悄悄换一个对比对象。由它们产生的门禁结论一并删除，
     * 拿它们做过对比基线的历史结论只断开引用（结论本身保留）
     */
    private void deleteRuns(List<EvaluationRunDO> runs) {
        for (EvaluationRunDO run : runs) {
            if ("RUNNING".equals(run.getStatus())) {
                throw new BusinessException(ErrorCode.CONFLICT, "评测正在执行，等它结束再删除: run #" + run.getId());
            }
        }
        if (runs.isEmpty()) {
            return;
        }
        List<Long> runIds = runs.stream().map(EvaluationRunDO::getId).toList();
        List<String> referrers = baselineReferrers(runIds);
        if (!referrers.isEmpty()) {
            throw new BusinessException(ErrorCode.CONFLICT,
                    "有评测记录被当作基线，先解除引用再删除（" + runLabels(runIds) + "）: " + String.join("、", referrers));
        }
        verdictMapper.delete(new LambdaQueryWrapper<EvalGateVerdictDO>().in(EvalGateVerdictDO::getRunId, runIds));
        verdictMapper.update(null, new LambdaUpdateWrapper<EvalGateVerdictDO>()
                .set(EvalGateVerdictDO::getBaselineRunId, null)
                .in(EvalGateVerdictDO::getBaselineRunId, runIds));
        runMapper.delete(new LambdaQueryWrapper<EvaluationRunDO>().in(EvaluationRunDO::getId, runIds));
    }

    private EvaluationRunDO requireRun(Long runId) {
        EvaluationRunDO run = Optional.ofNullable(runMapper.selectById(runId))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (!currentTenantId().equals(run.getTenantId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return run;
    }

    private static String runLabels(List<Long> runIds) {
        return runIds.stream().map(id -> "run #" + id).collect(Collectors.joining("、"));
    }

    /** 把这些评测记录当作基线的门禁（已删除的门禁由逻辑删除过滤掉）与回归规则 */
    private List<String> baselineReferrers(List<Long> runIds) {
        List<String> referrers = new ArrayList<>();
        for (EvalGateDO gate : gateMapper.selectList(new LambdaQueryWrapper<EvalGateDO>()
                .in(EvalGateDO::getBaselineRunId, runIds))) {
            referrers.add("评测门禁「" + gate.getName() + "」");
        }
        for (EvaluationRegressionRuleDO rule : regressionRuleMapper.selectList(
                new LambdaQueryWrapper<EvaluationRegressionRuleDO>()
                        .in(EvaluationRegressionRuleDO::getBaselineRunId, runIds))) {
            referrers.add("回归规则「" + rule.getName() + "」");
        }
        return referrers;
    }

    /** 引用这个数据集的门禁（已删除的不算）与回归规则 */
    private List<String> datasetReferrers(Long datasetId) {
        List<String> referrers = new ArrayList<>();
        for (EvalGateDO gate : gateMapper.selectList(new LambdaQueryWrapper<EvalGateDO>()
                .eq(EvalGateDO::getDatasetId, datasetId))) {
            referrers.add("评测门禁「" + gate.getName() + "」");
        }
        for (EvaluationRegressionRuleDO rule : regressionRuleMapper.selectList(
                new LambdaQueryWrapper<EvaluationRegressionRuleDO>()
                        .eq(EvaluationRegressionRuleDO::getDatasetId, datasetId))) {
            referrers.add("回归规则「" + rule.getName() + "」");
        }
        return referrers;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EvaluationDataset importDataset(MultipartFile file, String name, String agentType, String description) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        String yamlContent;
        try {
            yamlContent = new String(file.getBytes());
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, e);
        }
        EvaluationDatasetDTO dto = new EvaluationDatasetDTO();
        dto.setName(name != null && !name.isBlank() ? name : file.getOriginalFilename());
        dto.setAgentType(agentType);
        dto.setDescription(description);
        dto.setCasesYaml(yamlContent);
        return createDataset(dto);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public RunReport runEvaluation(Long datasetId, EvaluationRunDTO dto) {
        EvaluationDatasetDO dataset = getDatasetDO(datasetId);
        AgentDO agent = Optional.ofNullable(agentMapper.selectById(dto.getAgentId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.AGENT_NOT_FOUND));
        if (!currentTenantId().equals(agent.getTenantId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        List<TestCase> cases = parseCases(dataset.getCasesYaml());
        ScoringMethod method = dto.getScoringMethod() == null ? ScoringMethod.EXACT_MATCH : dto.getScoringMethod();
        EvaluationScorer scorer = Optional.ofNullable(scorerMap.get(method))
                .orElseThrow(() -> new BusinessException(ErrorCode.BAD_REQUEST));
        double threshold = dto.getThreshold() == null ? 0.7 : dto.getThreshold();

        List<CaseResult> results = new ArrayList<>();
        for (TestCase testCase : cases) {
            results.add(runSingleCase(agent, testCase, scorer, threshold));
        }

        RunReport report = buildReport(dataset, agent, method, threshold, results);
        EvaluationRunDO run = toRunDO(report);
        run.setStatus("COMPLETED");
        run.setTenantId(currentTenantId());
        run.setCreateBy(BaseContext.getUserId());
        // 当时生效的模型与提示词：门禁结论要能追溯到"测的是哪套配置"
        fillRunContext(run, agent, dto);
        run.setIsBaseline(0);
        try {
            run.setResultsJson(jsonMapper.writeValueAsString(results));
        } catch (JsonProcessingException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, e);
        }
        runMapper.insert(run);
        report.setRunId(run.getId());
        return report;
    }

    @Override
    public Long runEvaluationAsync(Long datasetId, EvaluationRunDTO dto) {
        EvaluationDatasetDO dataset = getDatasetDO(datasetId);
        AgentDO agent = Optional.ofNullable(agentMapper.selectById(dto.getAgentId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.AGENT_NOT_FOUND));
        if (!currentTenantId().equals(agent.getTenantId())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }

        EvaluationRunDO placeholder = new EvaluationRunDO();
        placeholder.setDatasetId(datasetId);
        placeholder.setDatasetName(dataset.getName());
        placeholder.setAgentId(agent.getAgentId());
        placeholder.setAgentType(agent.getAgentType());
        placeholder.setScoringMethod(dto.getScoringMethod() != null ? dto.getScoringMethod().name() : ScoringMethod.EXACT_MATCH.name());
        placeholder.setThresholdValue(toBigDecimal(dto.getThreshold() != null ? dto.getThreshold() : 0.7, 2));
        placeholder.setTotalCases(0);
        placeholder.setPassedCases(0);
        placeholder.setPassRate(toBigDecimal(0, 2));
        placeholder.setAvgScore(toBigDecimal(0, 4));
        placeholder.setAvgLatencyMs(0L);
        placeholder.setTotalTokens(0);
        placeholder.setStatus("RUNNING");
        placeholder.setTenantId(currentTenantId());
        placeholder.setCreateBy(BaseContext.getUserId());
        fillRunContext(placeholder, agent, dto);
        runMapper.insert(placeholder);

        Long runId = placeholder.getId();
        Long tenantId = currentTenantId();
        Long userId = BaseContext.getUserId();

        evaluationExecutor.execute(() -> {
            io.lumina.common.core.BaseContext.setTenantId(tenantId);
            io.lumina.common.core.BaseContext.setUserId(userId);
            try {
                // 直接执行评估逻辑，不调用 runEvaluation()（避免产生重复行）
                EvaluationDatasetDO asyncDataset = getDatasetDO(datasetId);
                AgentDO agent2 = Optional.ofNullable(agentMapper.selectById(dto.getAgentId()))
                        .orElseThrow(() -> new BusinessException(ErrorCode.AGENT_NOT_FOUND));
                List<TestCase> cases2 = parseCases(asyncDataset.getCasesYaml());
                ScoringMethod method2 = dto.getScoringMethod() == null ? ScoringMethod.EXACT_MATCH : dto.getScoringMethod();
                EvaluationScorer scorer2 = Optional.ofNullable(scorerMap.get(method2))
                        .orElseThrow(() -> new BusinessException(ErrorCode.BAD_REQUEST));
                double threshold2 = dto.getThreshold() == null ? 0.7 : dto.getThreshold();
                List<CaseResult> results2 = new ArrayList<>();
                for (TestCase tc : cases2) {
                    results2.add(runSingleCase(agent2, tc, scorer2, threshold2));
                }
                RunReport report = buildReport(asyncDataset, agent2, method2, threshold2, results2);

                EvaluationRunDO update = new EvaluationRunDO();
                update.setId(runId);
                update.setStatus("COMPLETED");
                update.setTotalCases(report.getTotalCases());
                update.setPassedCases(report.getPassedCases());
                update.setPassRate(toBigDecimal(report.getPassRate(), 2));
                update.setAvgScore(toBigDecimal(report.getAvgScore(), 4));
                update.setAvgLatencyMs(report.getAvgLatencyMs());
                update.setTotalTokens(report.getTotalTokens());
                update.setResultsJson(jsonMapper.writeValueAsString(report.getResults()));
                runMapper.updateById(update);
                try {
                    notificationEventPublisher.publish(
                            new NotificationEvent(userId, "EVALUATION",
                                    "评估完成", "评估任务已完成", "INFO",
                                    "evaluation_run", String.valueOf(runId), tenantId));
                } catch (Exception ex) {
                    log.warn("发送通知失败(不影响主流程): {}", ex.getMessage());
                }
            } catch (Exception e) {
                log.error("异步评估失败: runId={}", runId, e);
                EvaluationRunDO update = new EvaluationRunDO();
                update.setId(runId);
                update.setStatus("FAILED");
                try {
                    update.setResultsJson(jsonMapper.writeValueAsString(
                            Map.of("error", e.getMessage() != null ? e.getMessage() : "unknown")));
                } catch (Exception jsonEx) {
                    update.setResultsJson("{\"error\":\"unknown\"}");
                }
                runMapper.updateById(update);
                try {
                    notificationEventPublisher.publish(
                            new NotificationEvent(userId, "EVALUATION",
                                    "评估失败",
                                    "评估任务失败: " + (e.getMessage() != null ? e.getMessage() : "unknown"),
                                    "ERROR", "evaluation_run", String.valueOf(runId), tenantId));
                } catch (Exception ex) {
                    log.warn("发送通知失败(不影响主流程): {}", ex.getMessage());
                }
            } finally {
                io.lumina.common.core.BaseContext.clear();
            }
        });

        return runId;
    }

    @Override
    public RunReport getRunReport(Long runId) {
        EvaluationRunDO run = requireRun(runId);
        RunReport report = new RunReport();
        report.setRunId(run.getId());
        report.setDatasetId(run.getDatasetId());
        report.setDatasetName(run.getDatasetName());
        report.setAgentId(run.getAgentId());
        report.setAgentType(run.getAgentType());
        report.setScoringMethod(run.getScoringMethod() != null ? ScoringMethod.valueOf(run.getScoringMethod()) : ScoringMethod.EXACT_MATCH);
        report.setThreshold(run.getThresholdValue() != null ? run.getThresholdValue().doubleValue() : 0.7);
        report.setTotalCases(run.getTotalCases() != null ? run.getTotalCases() : 0);
        report.setPassedCases(run.getPassedCases() != null ? run.getPassedCases() : 0);
        report.setPassRate(run.getPassRate() != null ? run.getPassRate().doubleValue() : 0.0);
        report.setAvgScore(run.getAvgScore() != null ? run.getAvgScore().doubleValue() : 0.0);
        report.setAvgLatencyMs(run.getAvgLatencyMs() == null ? 0L : run.getAvgLatencyMs());
        report.setTotalTokens(run.getTotalTokens() == null ? 0 : run.getTotalTokens());
        report.setResults(parseResults(run.getResultsJson()));
        report.setCategoryStats(buildCategoryStats(report.getResults()));
        return report;
    }

    @Override
    public Map<String, Object> compareRuns(Long runIdA, Long runIdB) {
        RunReport reportA = getRunReport(runIdA);
        RunReport reportB = getRunReport(runIdB);

        Map<String, CaseResult> mapA = reportA.getResults().stream()
                .collect(Collectors.toMap(r -> r.getCaseId() != null ? r.getCaseId() : r.getInput(),
                        r -> r, (a, b) -> a));

        List<Map<String, Object>> caseComparison = new ArrayList<>();
        int improved = 0, regressed = 0, unchanged = 0;

        for (CaseResult resultB : reportB.getResults()) {
            String key = resultB.getCaseId() != null ? resultB.getCaseId() : resultB.getInput();
            CaseResult resultA = mapA.get(key);
            if (resultA == null) continue;

            double scoreDiff = resultB.getScore() - resultA.getScore();
            String trend = scoreDiff > 0.001 ? "IMPROVED" : scoreDiff < -0.001 ? "REGRESSED" : "UNCHANGED";
            if ("IMPROVED".equals(trend)) improved++;
            else if ("REGRESSED".equals(trend)) regressed++;
            else unchanged++;

            Map<String, Object> caseEntry = new HashMap<>();
            caseEntry.put("caseId", key);
            caseEntry.put("category", resultB.getCategory());
            caseEntry.put("input", resultB.getInput());
            caseEntry.put("scoreA", resultA.getScore());
            caseEntry.put("scoreB", resultB.getScore());
            caseEntry.put("scoreDiff", Math.round(scoreDiff * 1000) / 1000.0);
            caseEntry.put("passedA", resultA.isPassed());
            caseEntry.put("passedB", resultB.isPassed());
            caseEntry.put("trend", trend);
            caseComparison.add(caseEntry);
        }

        return Map.of(
                "runA", Map.of("runId", runIdA, "passRate", reportA.getPassRate(), "avgScore", reportA.getAvgScore()),
                "runB", Map.of("runId", runIdB, "passRate", reportB.getPassRate(), "avgScore", reportB.getAvgScore()),
                "passRateDiff", Math.round((reportB.getPassRate() - reportA.getPassRate()) * 1000) / 1000.0,
                "avgScoreDiff", Math.round((reportB.getAvgScore() - reportA.getAvgScore()) * 10000) / 10000.0,
                "improved", improved,
                "regressed", regressed,
                "unchanged", unchanged,
                "cases", caseComparison
        );
    }

    @Override
    public List<EvaluationRunDO> listRuns(Long datasetId) {
        LambdaQueryWrapper<EvaluationRunDO> wrapper = new LambdaQueryWrapper<EvaluationRunDO>()
                .eq(EvaluationRunDO::getTenantId, currentTenantId())
                .orderByDesc(EvaluationRunDO::getCreateTime);
        if (datasetId != null) {
            wrapper.eq(EvaluationRunDO::getDatasetId, datasetId);
        }
        return runMapper.selectList(wrapper);
    }

    @Override
    public List<EvaluationRunDO> getRunTrend(Long datasetId) {
        return runMapper.selectList(new LambdaQueryWrapper<EvaluationRunDO>()
                .eq(EvaluationRunDO::getTenantId, currentTenantId())
                .eq(EvaluationRunDO::getDatasetId, datasetId)
                .orderByAsc(EvaluationRunDO::getCreateTime));
    }

    /**
     * 从 Agent DB 配置构建 AgentConfig（评估时使用 Agent 专属配置而非全局默认）
     */
    private AgentConfig buildEvalConfig(AgentDO agent) {
        AgentConfig config = new AgentConfig();
        config.setAgentName(agent.getAgentName());
        config.setAgentType(agent.getAgentType());
        if (agent.getLlmConfig() != null && !agent.getLlmConfig().isBlank()) {
            try {
                AgentConfig.LLMConfig llmConfig = jsonMapper.readValue(agent.getLlmConfig(), AgentConfig.LLMConfig.class);
                config.setLlmConfig(llmConfig);
            } catch (Exception e) {
                log.debug("评估：解析 Agent LLM 配置失败，使用全局默认: {}", e.getMessage());
            }
        }
        return config;
    }

    private CaseResult runSingleCase(AgentDO agent, TestCase testCase, EvaluationScorer scorer, double threshold) {
        long start = System.currentTimeMillis();
        CaseResult caseResult = new CaseResult();
        caseResult.setCaseId(testCase.getId());
        caseResult.setInput(testCase.getInput());
        caseResult.setExpected(testCase.getExpected());
        caseResult.setCategory(testCase.getCategory());
        try {
            // 与在线执行同一套配置装配（生效 Prompt / LLM / 工具 / 知识库），否则评测跑的是 classpath 默认提示词
            AgentConfig evalConfig = agentService != null
                    ? agentService.buildExecutionConfig(agent.getAgentId())
                    : buildEvalConfig(agent);
            ExecuteResult executeResult = agentExecutionEngine.executeSync(agent.getAgentType(), testCase.getInput(), evalConfig, null);
            String actualOutput = outputSanitizer != null ? outputSanitizer.sanitize(executeResult.getResult()) : executeResult.getResult();
            caseResult.setActual(actualOutput);
            caseResult.setLatencyMs(executeResult.getDuration() == null ? System.currentTimeMillis() - start : executeResult.getDuration());
            fillTokenUsage(caseResult, executeResult.getTokenUsage());
            if (!Boolean.TRUE.equals(executeResult.getSuccess())) {
                caseResult.setErrorMessage(executeResult.getError());
            }
            ScoreResult scoreResult = scorer.score(testCase, actualOutput);
            caseResult.setScore(scoreResult.getScore());
            caseResult.setScoreDetail(scoreResult.getDetail());
            caseResult.setPassed(scoreResult.getScore() >= threshold && Boolean.TRUE.equals(executeResult.getSuccess()));
        } catch (Exception e) {
            log.warn("评估用例执行失败: caseId={}", testCase.getId(), e);
            caseResult.setLatencyMs(System.currentTimeMillis() - start);
            caseResult.setScore(0.0);
            caseResult.setPassed(false);
            caseResult.setErrorMessage(e.getMessage());
        }
        return caseResult;
    }

    private RunReport buildReport(EvaluationDatasetDO dataset, AgentDO agent, ScoringMethod method,
                                  double threshold, List<CaseResult> results) {
        int total = results.size();
        int passed = (int) results.stream().filter(CaseResult::isPassed).count();
        double avgScore = total == 0 ? 0.0 : results.stream().mapToDouble(CaseResult::getScore).average().orElse(0.0);
        long avgLatency = total == 0 ? 0L : Math.round(results.stream().mapToLong(CaseResult::getLatencyMs).average().orElse(0.0));
        int totalTokens = results.stream().mapToInt(CaseResult::getTotalTokens).sum();
        RunReport report = new RunReport();
        report.setDatasetId(dataset.getId());
        report.setDatasetName(dataset.getName());
        report.setAgentId(agent.getAgentId());
        report.setAgentType(agent.getAgentType());
        report.setScoringMethod(method);
        report.setThreshold(threshold);
        report.setTotalCases(total);
        report.setPassedCases(passed);
        report.setPassRate(total == 0 ? 0.0 : (double) passed / total);
        report.setAvgScore(avgScore);
        report.setAvgLatencyMs(avgLatency);
        report.setTotalTokens(totalTokens);
        report.setResults(results);
        report.setCategoryStats(buildCategoryStats(results));
        return report;
    }

    private Map<String, RunReport.CategoryStats> buildCategoryStats(List<CaseResult> results) {
        Map<String, List<CaseResult>> grouped = results.stream()
                .collect(Collectors.groupingBy(result -> StringUtils.hasText(result.getCategory()) ? result.getCategory() : "未分类"));
        Map<String, RunReport.CategoryStats> statsMap = new HashMap<>();
        grouped.forEach((category, categoryResults) -> {
            RunReport.CategoryStats stats = new RunReport.CategoryStats();
            int total = categoryResults.size();
            int passed = (int) categoryResults.stream().filter(CaseResult::isPassed).count();
            stats.setTotalCases(total);
            stats.setPassedCases(passed);
            stats.setPassRate(total == 0 ? 0.0 : (double) passed / total);
            stats.setAvgScore(categoryResults.stream().mapToDouble(CaseResult::getScore).average().orElse(0.0));
            statsMap.put(category, stats);
        });
        return statsMap;
    }

    private EvaluationRunDO toRunDO(RunReport report) {
        EvaluationRunDO run = new EvaluationRunDO();
        run.setDatasetId(report.getDatasetId());
        run.setDatasetName(report.getDatasetName());
        run.setAgentId(report.getAgentId());
        run.setAgentType(report.getAgentType());
        run.setScoringMethod(report.getScoringMethod().name());
        run.setThresholdValue(toBigDecimal(report.getThreshold(), 2));
        run.setTotalCases(report.getTotalCases());
        run.setPassedCases(report.getPassedCases());
        run.setPassRate(toBigDecimal(report.getPassRate(), 2));
        run.setAvgScore(toBigDecimal(report.getAvgScore(), 4));
        run.setAvgLatencyMs(report.getAvgLatencyMs());
        run.setTotalTokens(report.getTotalTokens());
        return run;
    }

    private BigDecimal toBigDecimal(double value, int scale) {
        return BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP);
    }

    private void fillTokenUsage(CaseResult result, ExecuteResult.TokenUsage tokenUsage) {
        if (tokenUsage == null) {
            return;
        }
        result.setPromptTokens(tokenUsage.getPromptTokens() == null ? 0 : tokenUsage.getPromptTokens());
        result.setCompletionTokens(tokenUsage.getCompletionTokens() == null ? 0 : tokenUsage.getCompletionTokens());
        result.setTotalTokens(tokenUsage.getTotalTokens() == null ? 0 : tokenUsage.getTotalTokens());
    }

    private EvaluationDatasetDO getDatasetDO(Long id) {
        EvaluationDatasetDO dataset = Optional.ofNullable(datasetMapper.selectById(id))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (!currentTenantId().equals(dataset.getTenantId()) || Integer.valueOf(1).equals(dataset.getIsDeleted())) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return dataset;
    }

    private EvaluationDataset toDataset(EvaluationDatasetDO dataset, List<TestCase> cases) {
        EvaluationDataset result = new EvaluationDataset();
        result.setId(dataset.getId());
        result.setName(dataset.getName());
        result.setDescription(dataset.getDescription());
        result.setAgentType(dataset.getAgentType());
        result.setCases(cases);
        result.setTenantId(dataset.getTenantId());
        if (dataset.getCreateTime() != null) {
            result.setCreateTime(dataset.getCreateTime().format(DATE_TIME_FORMATTER));
        }
        return result;
    }

    private List<TestCase> parseCases(String casesYaml) {
        try {
            JsonNode root = yamlMapper.readTree(casesYaml);
            JsonNode caseNode = root.has("cases") ? root.get("cases") : root;
            return yamlMapper.convertValue(caseNode, new TypeReference<List<TestCase>>() {});
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }

    private List<CaseResult> parseResults(String resultsJson) {
        if (!StringUtils.hasText(resultsJson)) {
            return List.of();
        }
        try {
            JsonNode node = jsonMapper.readTree(resultsJson);
            if (node == null || !node.isArray()) {
                // 失败的 run 存的是 {"error": ...} 而不是结果数组：没有用例结果可读，不当坏数据报错
                return List.of();
            }
            return jsonMapper.convertValue(node, new TypeReference<List<CaseResult>>() {});
        } catch (JsonProcessingException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, e);
        }
    }

    private Long currentTenantId() {
        return BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
    }

    /** 数据集启用的回归规则取第一条：不用 LIMIT（方言），规则重复配置时也不让回归失败 */
    private EvaluationRegressionRuleDO firstEnabledRule(Long datasetId) {
        List<EvaluationRegressionRuleDO> rules = regressionRuleMapper.selectList(
                new LambdaQueryWrapper<EvaluationRegressionRuleDO>()
                        .eq(EvaluationRegressionRuleDO::getDatasetId, datasetId)
                        .eq(EvaluationRegressionRuleDO::getEnabled, 1));
        return rules.isEmpty() ? null : rules.get(0);
    }

    /**
     * 数据集当前标记为基线的 run（多条时取最新一条）。门禁检查与批量回归共用；
     * 不用 LIMIT（方言），create_time 只到秒——同一秒标记的追加 id 定序
     */
    static EvaluationRunDO latestBaselineRun(EvaluationRunMapper runMapper, Long datasetId) {
        List<EvaluationRunDO> baselines = runMapper.selectList(new LambdaQueryWrapper<EvaluationRunDO>()
                .eq(EvaluationRunDO::getDatasetId, datasetId)
                .eq(EvaluationRunDO::getIsBaseline, 1)
                .orderByDesc(EvaluationRunDO::getCreateTime)
                .orderByDesc(EvaluationRunDO::getId));
        return baselines.isEmpty() ? null : baselines.get(0);
    }

    /**
     * 运行记录上的"当时生效的是什么"：模型取 Agent 专属配置，没有则取全局默认；
     * 提示词取请求里指定的，没指定则取该 Agent 类型当前生效的
     */
    private void fillRunContext(EvaluationRunDO run, AgentDO agent, EvaluationRunDTO dto) {
        String[] modelInfo = resolveModelInfo(agent);
        run.setModelName(modelInfo[0]);
        run.setProvider(modelInfo[1]);
        String promptName = dto.getPromptName();
        Integer promptVersion = dto.getPromptVersion();
        if (!StringUtils.hasText(promptName) && StringUtils.hasText(agent.getAgentType())) {
            PromptDO active = promptService.getActive(agent.getAgentType().toLowerCase());
            if (active != null) {
                promptName = active.getName();
                promptVersion = active.getVersion();
            }
        }
        run.setPromptName(promptName);
        run.setPromptVersion(promptVersion);
    }

    /** [模型名, 协议]：Agent 专属配置里写了就用它；没写（运行时用全局默认）就记全局默认 */
    private String[] resolveModelInfo(AgentDO agent) {
        if (StringUtils.hasText(agent.getLlmConfig())) {
            try {
                JsonNode config = jsonMapper.readTree(agent.getLlmConfig());
                String modelName = config.path("modelName").asText(null);
                if (StringUtils.hasText(modelName)) {
                    String modelType = config.path("modelType").asText(null);
                    return new String[]{modelName, StringUtils.hasText(modelType) ? modelType : "default"};
                }
            } catch (Exception ignored) {}
        }
        LuminaAgentProperties.LLMConfig defaults = agentProperties.getLlm();
        return defaults != null ? new String[]{defaults.getModel(), defaults.getType()} : new String[]{null, null};
    }

    // ==================== 评估回归（3.3.0 新增） ====================

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void markBaseline(Long runId) {
        EvaluationRunDO run = runMapper.selectById(runId);
        if (run == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "评估 run 不存在: " + runId);
        }

        // 清除同数据集的其他基线标记
        LambdaQueryWrapper<EvaluationRunDO> clearWrapper = new LambdaQueryWrapper<>();
        clearWrapper.eq(EvaluationRunDO::getDatasetId, run.getDatasetId())
                .eq(EvaluationRunDO::getIsBaseline, 1);
        EvaluationRunDO clearUpdate = new EvaluationRunDO();
        clearUpdate.setIsBaseline(0);
        runMapper.update(clearUpdate, clearWrapper);

        // 标记当前 run 为基线
        run.setIsBaseline(1);
        runMapper.updateById(run);

        log.info("已标记基线 run: runId={}, datasetId={}", runId, run.getDatasetId());
    }

    @Override
    public Map<String, Object> runBatchRegression(BatchRegressionDTO dto) {
        log.info("批量回归测试: datasets={}, agentId={}, promptName={}", dto.getDatasetIds(), dto.getAgentId(), dto.getPromptName());

        List<Map<String, Object>> datasetResults = new ArrayList<>();
        int totalDatasets = dto.getDatasetIds().size();
        int totalPassed = 0;
        int totalRegressed = 0;

        for (Long datasetId : dto.getDatasetIds()) {
            try {
                EvaluationRunDTO runDto = new EvaluationRunDTO();
                runDto.setAgentId(dto.getAgentId());
                runDto.setScoringMethod(dto.getScoringMethod());
                runDto.setThreshold(dto.getThreshold());
                runDto.setPromptName(dto.getPromptName());
                runDto.setPromptVersion(dto.getPromptVersion());

                // 执行评估
                RunReport report = runEvaluation(datasetId, runDto);

                // 刚创建的那次 run：按 runEvaluation 返回的 runId 取（不再按 createTime 猜最新一条：
                // DATETIME 秒级精度下并发 / 同秒的多次 run 会取错）
                EvaluationRunDO latestRun = report.getRunId() != null ? runMapper.selectById(report.getRunId()) : null;

                Map<String, Object> dsResult = new HashMap<>();
                dsResult.put("datasetId", datasetId);
                dsResult.put("runId", latestRun != null ? latestRun.getId() : null);
                dsResult.put("passRate", latestRun != null ? latestRun.getPassRate() : null);
                dsResult.put("totalCases", latestRun != null ? latestRun.getTotalCases() : 0);
                dsResult.put("passedCases", latestRun != null ? latestRun.getPassedCases() : 0);
                dsResult.put("status", "COMPLETED");

                // 与基线对比（优先用 DTO 指定的基线，否则回退到回归规则配置的基线）
                EvaluationRegressionRuleDO rule = firstEnabledRule(datasetId);
                Long baselineRunId = dto.getBaselineRunId() != null ? dto.getBaselineRunId()
                        : (rule != null ? rule.getBaselineRunId() : null);
                if (baselineRunId == null) {
                    // 再回退到数据集当前标记的基线 run（没有基线就不算回归）
                    EvaluationRunDO datasetBaseline = latestBaselineRun(runMapper, datasetId);
                    baselineRunId = datasetBaseline != null ? datasetBaseline.getId() : null;
                }
                dsResult.put("baselineRunId", baselineRunId);
                if (baselineRunId != null) {
                    EvaluationRunDO baseline = runMapper.selectById(baselineRunId);
                    if (baseline != null && latestRun != null) {
                        int regressed = compareRegressed(baseline, latestRun);
                        dsResult.put("regressed", regressed);
                        totalRegressed += regressed;
                        // 回归超过规则阈值时触发告警（alert_webhook 直连 + 站内通知）
                        triggerRegressionAlert(rule, datasetId, latestRun, regressed);
                    }
                }

                if (latestRun != null) {
                    totalPassed += latestRun.getPassedCases() != null ? latestRun.getPassedCases() : 0;
                }
                datasetResults.add(dsResult);

            } catch (Exception e) {
                log.error("数据集 {} 回归测试失败", datasetId, e);
                Map<String, Object> dsResult = new HashMap<>();
                dsResult.put("datasetId", datasetId);
                dsResult.put("status", "FAILED");
                dsResult.put("error", e.getMessage());
                datasetResults.add(dsResult);
            }
        }

        Map<String, Object> report = new HashMap<>();
        report.put("totalDatasets", totalDatasets);
        report.put("completedDatasets", datasetResults.stream().filter(r -> "COMPLETED".equals(r.get("status"))).count());
        report.put("totalPassedCases", totalPassed);
        report.put("totalRegressedCases", totalRegressed);
        report.put("baselineRunId", dto.getBaselineRunId());
        report.put("promptName", dto.getPromptName());
        report.put("promptVersion", dto.getPromptVersion());
        report.put("datasetResults", datasetResults);
        report.put("pass", totalRegressed == 0);

        log.info("批量回归测试完成: pass={}, regressed={}", totalRegressed == 0, totalRegressed);
        return report;
    }

    /**
     * 触发评估回归告警：回归用例数超过规则阈值时，
     * 直发规则配置的 alert_webhook（复用 WebhookSender 统一出口）并发送站内通知
     */
    private void triggerRegressionAlert(EvaluationRegressionRuleDO rule, Long datasetId,
                                        EvaluationRunDO run, int regressed) {
        if (rule == null) {
            return;
        }
        int maxRegressed = rule.getMaxRegressed() != null ? rule.getMaxRegressed() : 0;
        if (regressed <= maxRegressed) {
            return;
        }
        NotificationEvent event = new NotificationEvent(
                BaseContext.getUserId(), "EVALUATION",
                "评估回归告警: " + rule.getName(),
                String.format("数据集 %d 回归用例数 %d 超过阈值 %d（run=%d）",
                        datasetId, regressed, maxRegressed, run.getId()),
                "WARN", "evaluation_run", String.valueOf(run.getId()), currentTenantId());
        if (webhookSender != null && StringUtils.hasText(rule.getAlertWebhook())) {
            try {
                boolean success = webhookSender.sendToUrl(rule.getAlertWebhook(), null, event);
                log.info("评估回归告警 webhook 已发送: ruleId={}, success={}", rule.getId(), success);
            } catch (Exception e) {
                log.warn("评估回归告警 webhook 发送失败(不影响主流程): {}", e.getMessage());
            }
        }
        try {
            notificationEventPublisher.publish(event);
        } catch (Exception e) {
            log.warn("评估回归告警通知发送失败(不影响主流程): {}", e.getMessage());
        }
    }

    /** 回归判定的通过率降幅阈值：5 个百分点（passRate 存的是 0..1 的比例） */
    static final double REGRESSION_PASS_RATE_DROP = 0.05;

    /**
     * 对比两次 run 的回归用例数：passRate 下降超过 5 个百分点时，按通过用例数的减少量计回归
     *
     * <p>passRate 落库是 0..1 的比例（两位小数），阈值也必须是同一量纲——此前写的是 5.0（当成百分数），
     * 分支永远走不到，回归判定恒为 0、门禁恒为 pass。
     */
    static int compareRegressed(EvaluationRunDO baseline, EvaluationRunDO current) {
        if (baseline.getPassRate() != null && current.getPassRate() != null) {
            double diff = baseline.getPassRate().doubleValue() - current.getPassRate().doubleValue();
            if (diff > REGRESSION_PASS_RATE_DROP) {
                int baselinePassed = baseline.getPassedCases() != null ? baseline.getPassedCases() : 0;
                int currentPassed = current.getPassedCases() != null ? current.getPassedCases() : 0;
                return Math.max(0, baselinePassed - currentPassed);
            }
        }
        return 0;
    }

    @Override
    public Map<String, Object> comparePromptVersions(String name, int versionA, int versionB) {
        // 通过 PromptMapper 查询两个版本
        // 由于 PromptService 在另一个模块，这里直接用 Mapper
        LambdaQueryWrapper<io.lumina.agent.infrastructure.entity.PromptDO> wrapperA = new LambdaQueryWrapper<>();
        wrapperA.eq(io.lumina.agent.infrastructure.entity.PromptDO::getName, name)
                .eq(io.lumina.agent.infrastructure.entity.PromptDO::getVersion, versionA);
        io.lumina.agent.infrastructure.entity.PromptDO promptA = promptMapper.selectOne(wrapperA);

        LambdaQueryWrapper<io.lumina.agent.infrastructure.entity.PromptDO> wrapperB = new LambdaQueryWrapper<>();
        wrapperB.eq(io.lumina.agent.infrastructure.entity.PromptDO::getName, name)
                .eq(io.lumina.agent.infrastructure.entity.PromptDO::getVersion, versionB);
        io.lumina.agent.infrastructure.entity.PromptDO promptB = promptMapper.selectOne(wrapperB);

        if (promptA == null || promptB == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND,
                    "Prompt 版本不存在: " + name + " v" + versionA + " 或 v" + versionB);
        }

        // 行级 diff
        String[] linesA = promptA.getContent().split("\n");
        String[] linesB = promptB.getContent().split("\n");

        List<Map<String, Object>> diff = new ArrayList<>();
        int maxLines = Math.max(linesA.length, linesB.length);
        for (int i = 0; i < maxLines; i++) {
            String lineA = i < linesA.length ? linesA[i] : null;
            String lineB = i < linesB.length ? linesB[i] : null;

            if (lineA != null && lineB != null && lineA.equals(lineB)) {
                continue; // 相同行跳过
            }

            Map<String, Object> diffEntry = new HashMap<>();
            diffEntry.put("line", i + 1);
            if (lineA == null) {
                diffEntry.put("type", "ADDED");
                diffEntry.put("content", lineB);
            } else if (lineB == null) {
                diffEntry.put("type", "REMOVED");
                diffEntry.put("content", lineA);
            } else {
                diffEntry.put("type", "MODIFIED");
                diffEntry.put("oldContent", lineA);
                diffEntry.put("newContent", lineB);
            }
            diff.add(diffEntry);
        }

        Map<String, Object> result = new HashMap<>();
        result.put("name", name);
        result.put("versionA", versionA);
        result.put("versionB", versionB);
        result.put("diffLines", diff);
        result.put("totalChanges", diff.size());
        return result;
    }
}
