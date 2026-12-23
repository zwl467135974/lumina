package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.lumina.agent.api.dto.TraceSampleDTO;
import io.lumina.agent.api.dto.TraceToDatasetDTO;
import io.lumina.agent.api.vo.AgentTraceVO;
import io.lumina.agent.api.vo.EvalDatasetCaseVO;
import io.lumina.agent.api.vo.TraceSampleVO;
import io.lumina.agent.api.vo.TraceScoreVO;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.evaluation.model.TestCase;
import io.lumina.agent.infrastructure.entity.EvalTraceScoreDO;
import io.lumina.agent.infrastructure.entity.EvaluationDatasetDO;
import io.lumina.agent.infrastructure.mapper.EvalTraceScoreMapper;
import io.lumina.agent.infrastructure.mapper.EvaluationDatasetMapper;
import io.lumina.agent.service.AgentTraceService;
import io.lumina.agent.service.TraceScoreService;
import io.lumina.agent.service.support.InternalLlmClient;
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
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 轨迹抽样评分实现（D3）
 *
 * <p>评审走 {@link InternalLlmClient}（预算 / 熔断 / Trace / token 计量与其它内部调用一致）：模型给出 1-5 分与理由，
 * 归一化成 0..1（(x-1)/4），达到 0.6 记及格。同一条轨迹只评一次（(tenant_id, trace_uuid) 唯一）。
 * 转数据集：把评分样本的输入与调用方给的期望回答追加成数据集的一条用例（YAML 追加、case_count 更新）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@Validated
@RequiredArgsConstructor
public class TraceScoreServiceImpl implements TraceScoreService {

    static final String PURPOSE = "trace-judge";
    /** 及格线（0..1）：(x-1)/4 ≥ 0.6 等价于评审分 ≥ 3.4 */
    static final double PASS_SCORE = 0.6;
    static final int TEXT_MAX = 4000;
    static final int REASON_MAX = 2000;
    static final String DEFAULT_CATEGORY = "bad_case";
    static final Pattern SCORE_PATTERN = Pattern.compile("分数[：:]\\s*(\\d+(?:\\.\\d+)?)");

    static final String JUDGE_PROMPT = """
            你是 Agent 执行质量评审。根据用户的输入与 Agent 的最终输出，评估这次执行的质量并打分（1-5 分，可带小数）：
            5 = 完整、准确、直接回答了用户的问题；3 = 基本回答但有明显不足；1 = 没回答、答非所问或存在明显错误。
            如果执行状态是 FAILED，最多给 2 分。
            只输出两行：第一行「分数：X」，第二行「理由：一句话说明」。
            """;

    private final EvalTraceScoreMapper scoreMapper;
    private final AgentTraceService agentTraceService;
    private final EvaluationDatasetMapper datasetMapper;
    private final InternalLlmClient llmClient;
    private final LuminaAgentProperties agentProperties;
    private final ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory());

    @Override
    public TraceSampleVO sample(TraceSampleDTO dto) {
        int limit = dto != null && dto.getLimit() != null ? dto.getLimit() : 5;
        int fetch = Math.min(100, Math.max(limit * 4, 20));
        Long agentId = dto != null ? dto.getAgentId() : null;
        String status = dto != null && Boolean.TRUE.equals(dto.getOnlyFailed()) ? "FAILED" : null;

        PageResult<AgentTraceVO> page = agentTraceService.list(agentId, status, 1, fetch);
        List<AgentTraceVO> candidates = page.getList() != null ? page.getList() : List.of();
        Set<String> scored = alreadyScored(candidates);

        TraceSampleVO result = new TraceSampleVO();
        List<TraceScoreVO> scores = new ArrayList<>();
        int skipped = 0;
        int failed = 0;
        for (AgentTraceVO trace : candidates) {
            if (scores.size() >= limit) {
                break;
            }
            // 内部 LLM 调用（复杂度路由 / 策略编译 / 评审 / 记忆整理等）不是面向用户的执行，不评
            if (scored.contains(trace.getTraceUuid()) || isInternalLlm(trace)
                    || !StringUtils.hasText(trace.getInputText()) || !StringUtils.hasText(trace.getOutputText())) {
                skipped++;
                continue;
            }
            try {
                JudgeResult judged = judge(trace);
                EvalTraceScoreDO row = new EvalTraceScoreDO();
                row.setTenantId(currentTenantId());
                row.setTraceUuid(trace.getTraceUuid());
                row.setAgentId(trace.getAgentId());
                row.setAgentName(trace.getAgentName());
                row.setInputText(truncate(trace.getInputText(), TEXT_MAX));
                row.setOutputText(truncate(trace.getOutputText(), TEXT_MAX));
                row.setScore(BigDecimal.valueOf(judged.score()).setScale(4, RoundingMode.HALF_UP));
                row.setPassed(judged.score() >= PASS_SCORE ? 1 : 0);
                row.setReason(truncate(judged.reason(), REASON_MAX));
                row.setJudgeModel(agentProperties != null && agentProperties.getLlm() != null
                        ? agentProperties.getLlm().getModel() : null);
                row.setCreateBy(BaseContext.getUserId());
                row.setCreateTime(LocalDateTime.now());
                scoreMapper.insert(row);
                scores.add(toVO(row));
            } catch (RuntimeException e) {
                if (scores.isEmpty()) {
                    // 第一条就失败（如未配置模型 Key / 预算超限）：直接报出来，不要静默返回 0 条
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "轨迹评审调用失败: " + e.getMessage());
                }
                failed++;
                log.warn("轨迹评审失败，跳过: traceUuid={}, error={}", trace.getTraceUuid(), e.getMessage());
            }
        }
        result.setSampled(scores.size());
        result.setSkipped(skipped);
        result.setFailed(failed);
        result.setScores(scores);
        log.info("轨迹抽样评分完成: sampled={}, skipped={}, failed={}, agentId={}", scores.size(), skipped, failed, agentId);
        return result;
    }

    @Override
    public PageResult<TraceScoreVO> page(Long agentId, Boolean passed, int pageNum, int pageSize) {
        LambdaQueryWrapper<EvalTraceScoreDO> wrapper = Wrappers.<EvalTraceScoreDO>lambdaQuery()
                .eq(EvalTraceScoreDO::getTenantId, currentTenantId())
                .eq(agentId != null, EvalTraceScoreDO::getAgentId, agentId)
                .eq(passed != null, EvalTraceScoreDO::getPassed, passed != null && passed ? 1 : 0)
                .orderByDesc(EvalTraceScoreDO::getCreateTime).orderByDesc(EvalTraceScoreDO::getId);
        Page<EvalTraceScoreDO> page = scoreMapper.selectPage(new Page<>(pageNum, pageSize), wrapper);
        PageResult<TraceScoreVO> result = new PageResult<>();
        result.setPageNum(pageNum);
        result.setPageSize(pageSize);
        result.setTotal(page.getTotal());
        result.setPages((int) page.getPages());
        result.setList(page.getRecords().stream().map(TraceScoreServiceImpl::toVO).toList());
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public EvalDatasetCaseVO toDataset(Long scoreId, TraceToDatasetDTO dto) {
        EvalTraceScoreDO score = scoreId != null ? scoreMapper.selectById(scoreId) : null;
        if (score == null || !currentTenantId().equals(score.getTenantId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "轨迹评分不存在: " + scoreId);
        }
        EvaluationDatasetDO dataset = datasetMapper.selectById(dto.getDatasetId());
        if (dataset == null || !currentTenantId().equals(dataset.getTenantId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "数据集不存在: " + dto.getDatasetId());
        }
        List<TestCase> cases = new ArrayList<>(parseCases(dataset.getCasesYaml()));
        String traceUuid = score.getTraceUuid() != null ? score.getTraceUuid() : "";
        String caseId = "trace-" + traceUuid.substring(0, Math.min(8, traceUuid.length()));
        if (cases.stream().anyMatch(c -> caseId.equals(c.getId()))) {
            throw new BusinessException(ErrorCode.CONFLICT, "这条轨迹已经转成过数据集用例: " + caseId);
        }
        TestCase item = new TestCase();
        item.setId(caseId);
        item.setInput(score.getInputText());
        item.setExpected(dto.getExpected().trim());
        item.setCategory(StringUtils.hasText(dto.getCategory()) ? dto.getCategory().trim() : DEFAULT_CATEGORY);
        Map<String, String> tags = new LinkedHashMap<>();
        tags.put("source", "trace_score");
        tags.put("traceUuid", traceUuid);
        item.setTags(tags);
        cases.add(item);

        String yaml;
        try {
            yaml = yamlMapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("cases", cases));
        } catch (JsonProcessingException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "用例序列化失败: " + e.getMessage());
        }
        EvaluationDatasetDO update = new EvaluationDatasetDO();
        update.setId(dataset.getId());
        update.setCasesYaml(yaml);
        update.setCaseCount(cases.size());
        update.setUpdateTime(LocalDateTime.now());
        datasetMapper.updateById(update);
        log.info("轨迹评分样本已转为数据集用例: scoreId={}, datasetId={}, caseId={}, caseCount={}",
                scoreId, dataset.getId(), caseId, cases.size());

        EvalDatasetCaseVO vo = new EvalDatasetCaseVO();
        vo.setDatasetId(dataset.getId());
        vo.setCaseId(caseId);
        vo.setCaseCount(cases.size());
        return vo;
    }

    // ==================== 评审 ====================

    record JudgeResult(double score, String reason) {
    }

    private JudgeResult judge(AgentTraceVO trace) {
        String user = "用户输入：\n" + truncate(trace.getInputText(), TEXT_MAX)
                + "\n\nAgent 最终输出：\n" + truncate(trace.getOutputText(), TEXT_MAX)
                + "\n\n执行状态：" + trace.getStatus();
        InternalLlmClient.Result result = llmClient.complete(InternalLlmClient.Request.builder()
                .purpose(PURPOSE)
                .systemPrompt(JUDGE_PROMPT)
                .messages(List.of(Msg.builder().role(MsgRole.USER).textContent(user).build()))
                .build());
        return parseJudge(result != null ? result.text() : null);
    }

    static JudgeResult parseJudge(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalStateException("评审模型没有返回内容");
        }
        Matcher matcher = SCORE_PATTERN.matcher(text);
        if (!matcher.find()) {
            throw new IllegalStateException("评审模型没有给出分数: " + truncate(text.trim(), 80));
        }
        double raw = Double.parseDouble(matcher.group(1));
        double clamped = Math.max(1.0, Math.min(5.0, raw));
        double score = Math.round((clamped - 1.0) / 4.0 * 10000) / 10000.0;
        return new JudgeResult(score, text.trim());
    }

    // ==================== 内部 ====================

    static boolean isInternalLlm(AgentTraceVO trace) {
        return InternalLlmClient.AGENT_TYPE.equalsIgnoreCase(trace.getAgentType());
    }

    private Set<String> alreadyScored(List<AgentTraceVO> candidates) {
        List<String> uuids = candidates.stream().map(AgentTraceVO::getTraceUuid)
                .filter(StringUtils::hasText).toList();
        if (uuids.isEmpty()) {
            return Set.of();
        }
        return scoreMapper.selectList(Wrappers.<EvalTraceScoreDO>lambdaQuery()
                        .in(EvalTraceScoreDO::getTraceUuid, uuids))
                .stream().map(EvalTraceScoreDO::getTraceUuid).collect(Collectors.toSet());
    }

    private List<TestCase> parseCases(String casesYaml) {
        if (!StringUtils.hasText(casesYaml)) {
            return List.of();
        }
        try {
            JsonNode root = yamlMapper.readTree(casesYaml);
            if (root == null) {
                return List.of();
            }
            JsonNode caseNode = root.has("cases") ? root.get("cases") : root;
            return yamlMapper.convertValue(caseNode, new TypeReference<List<TestCase>>() {
            });
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "数据集用例无法解析: " + e.getMessage());
        }
    }

    private static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max) + "…";
    }

    private static TraceScoreVO toVO(EvalTraceScoreDO row) {
        TraceScoreVO vo = new TraceScoreVO();
        vo.setId(row.getId());
        vo.setTraceUuid(row.getTraceUuid());
        vo.setAgentId(row.getAgentId());
        vo.setAgentName(row.getAgentName());
        vo.setInputText(row.getInputText());
        vo.setOutputText(row.getOutputText());
        vo.setScore(row.getScore());
        vo.setPassed(row.getPassed() != null && row.getPassed() == 1);
        vo.setReason(row.getReason());
        vo.setJudgeModel(row.getJudgeModel());
        vo.setCreateTime(row.getCreateTime());
        return vo;
    }

    private static Long currentTenantId() {
        return BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
    }
}
