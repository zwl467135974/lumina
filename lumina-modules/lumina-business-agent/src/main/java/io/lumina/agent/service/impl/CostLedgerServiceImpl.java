package io.lumina.agent.service.impl;

import io.lumina.agent.api.vo.CostAttributionVO;
import io.lumina.agent.api.vo.CostBucketVO;
import io.lumina.agent.api.vo.CostSpanGroupVO;
import io.lumina.agent.api.vo.CostSpanVO;
import io.lumina.agent.infrastructure.entity.CostSpanDO;
import io.lumina.agent.infrastructure.mapper.CostSpanMapper;
import io.lumina.agent.service.CostLedgerService;
import io.lumina.common.core.BaseContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 成本账本读取与维护
 *
 * <p>归因的每个维度是一次分组查询（按天 + 维度 + 计价来源分组），跨天与跨计价来源的合并、占比、排序取前 N
 * 都在这里算——SQL 只做分组求和。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CostLedgerServiceImpl implements CostLedgerService {

    private static final String DIMENSION_AGENT = "agent";
    private static final String DIMENSION_CONVERSATION = "conversation";
    private static final String DIMENSION_SUB_AGENT = "subAgent";
    private static final String DIMENSION_TOOL = "tool";
    private static final String DIMENSION_MODEL = "model";
    /** 其它值按执行者类型分组 */
    private static final String DIMENSION_CALLER_TYPE = "callerType";

    private static final String SPAN_MODEL = "MODEL";
    private static final String SPAN_TOOL = "TOOL";

    private static final int DEFAULT_DAYS = 30;
    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 100;
    private static final int MAX_DAYS = 365;
    private static final int CLEANUP_BATCH_SIZE = 1000;

    private final CostSpanMapper costSpanMapper;

    @Override
    public CostAttributionVO getAttribution(Integer days, Integer limit) {
        int effectiveDays = days == null || days <= 0 ? DEFAULT_DAYS : Math.min(days, MAX_DAYS);
        int top = limit == null || limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        LocalDate to = LocalDate.now();
        LocalDate from = to.minusDays(effectiveDays - 1L);
        Long tenantId = currentTenantId();

        // 模型、工具两个维度的分组行各查一次：合计与"按模型 / 按工具"共用
        List<CostSpanGroupVO> modelRows = select(tenantId, from, to, DIMENSION_MODEL, SPAN_MODEL);
        List<CostSpanGroupVO> toolRows = select(tenantId, from, to, DIMENSION_TOOL, SPAN_TOOL);
        CostServiceImpl.Totals model = CostServiceImpl.totalsOf(modelRows);
        CostServiceImpl.Totals tool = CostServiceImpl.totalsOf(toolRows);
        BigDecimal totalCost = model.cost;

        CostAttributionVO vo = new CostAttributionVO();
        vo.setFromDate(from);
        vo.setToDate(to);
        vo.setCurrency("CNY");
        vo.setTotalCost(scale4(totalCost));
        vo.setModelCalls(model.calls);
        vo.setToolCalls(tool.calls);
        vo.setTraces(costSpanMapper.countTraces(tenantId, from, to));
        vo.setInputTokens(model.inputTokens);
        vo.setCachedTokens(model.cachedTokens);
        vo.setOutputTokens(model.outputTokens);
        vo.setTotalTokens(model.inputTokens + model.outputTokens);
        vo.setFallbackPricedCalls(model.fallbackCalls);
        vo.setDefaultPricedCalls(model.defaultCalls);
        vo.setLedgerSince(costSpanMapper.selectEarliestDate(tenantId));

        vo.setByActorType(buckets(select(tenantId, from, to, DIMENSION_CALLER_TYPE, SPAN_MODEL),
                row -> row.getCallerType(), row -> null, row -> null, CostBucketVO::getCost, Integer.MAX_VALUE, totalCost));
        vo.setByAgent(buckets(select(tenantId, from, to, DIMENSION_AGENT, SPAN_MODEL),
                row -> String.valueOf(row.getAgentId()), CostSpanGroupVO::getAgentName, row -> null,
                CostBucketVO::getCost, top, totalCost));
        vo.setByConversation(buckets(select(tenantId, from, to, DIMENSION_CONVERSATION, SPAN_MODEL),
                CostSpanGroupVO::getConversationUuid, row -> null, row -> null, CostBucketVO::getCost, top, totalCost));
        // 同名的子 Agent（Supervisor / Summarizer / Executor-N 这类编排角色）在各个 Agent 下都有：按"所属 Agent + 名字"各算一项，
        // 不然两个 Agent 的 Summarizer 会被并成一项、只挂第一个 Agent 的名字
        vo.setBySubAgent(buckets(select(tenantId, from, to, DIMENSION_SUB_AGENT, SPAN_MODEL),
                row -> row.getAgentId() + "/" + row.getCallerName(), CostSpanGroupVO::getCallerName, CostSpanGroupVO::getAgentName,
                CostBucketVO::getCost, top, totalCost));
        vo.setByModel(buckets(modelRows,
                row -> row.getProvider() + "/" + row.getModelName(), CostSpanGroupVO::getModelName,
                CostSpanGroupVO::getProvider, CostBucketVO::getCost, top, totalCost));
        // 工具没有直接费用：按估算占用的上下文从大到小
        vo.setByTool(buckets(toolRows,
                CostSpanGroupVO::getToolName, CostSpanGroupVO::getToolName, row -> null,
                bucket -> bucket.getEstTokens() == null ? null : BigDecimal.valueOf(bucket.getEstTokens()),
                top, null));
        return vo;
    }

    @Override
    public List<CostSpanVO> listSpans(String traceUuid) {
        List<CostSpanVO> result = new ArrayList<>();
        for (CostSpanDO row : costSpanMapper.selectByTraceUuid(traceUuid)) {
            CostSpanVO vo = new CostSpanVO();
            vo.setTraceUuid(row.getTraceUuid());
            vo.setSeq(row.getSeq());
            vo.setSpanType(row.getSpanType());
            vo.setCallerType(row.getCallerType());
            vo.setCallerName(row.getCallerName());
            vo.setToolName(row.getToolName());
            vo.setAgentId(row.getAgentId());
            vo.setAgentName(row.getAgentName());
            vo.setProvider(row.getProvider());
            vo.setModelName(row.getModelName());
            vo.setInputTokens(row.getInputTokens());
            vo.setCachedTokens(row.getCachedTokens());
            vo.setOutputTokens(row.getOutputTokens());
            vo.setInputChars(row.getInputChars());
            vo.setResultChars(row.getResultChars());
            vo.setEstTokens(row.getEstTokens());
            vo.setSuccess(!Integer.valueOf(0).equals(row.getSuccess()));
            vo.setDurationMs(row.getDurationMs());
            vo.setInputPrice(row.getInputPrice());
            vo.setCachedPrice(row.getCachedPrice());
            vo.setOutputPrice(row.getOutputPrice());
            vo.setCost(row.getCost());
            vo.setPricingSource(row.getPricingSource());
            vo.setCreateTime(row.getCreateTime());
            result.add(vo);
        }
        return result;
    }

    @Override
    public int cleanupExpired(int retentionDays) {
        LocalDate cutoff = LocalDate.now().minusDays(retentionDays);
        int totalDeleted = 0;
        // 分批删除避免大事务锁表
        int deleted;
        do {
            deleted = costSpanMapper.deleteOlderThan(cutoff, CLEANUP_BATCH_SIZE);
            totalDeleted += deleted;
        } while (deleted >= CLEANUP_BATCH_SIZE);

        log.info("成本账本清理完成: retentionDays={}, cutoff={}, deleted={}", retentionDays, cutoff, totalDeleted);
        return totalDeleted;
    }

    /**
     * 把分组行合并成每个分组一项，排序取前 N，并算占比
     *
     * @param orderField 排序依据（null 排最后）
     * @param totalCost  模型调用费用合计（算占比）；为 null 表示这个维度没有费用、不算占比
     */
    private static List<CostBucketVO> buckets(List<CostSpanGroupVO> rows,
                                              Function<CostSpanGroupVO, String> keyOf,
                                              Function<CostSpanGroupVO, String> nameOf,
                                              Function<CostSpanGroupVO, String> detailOf,
                                              Function<CostBucketVO, BigDecimal> orderField,
                                              int limit, BigDecimal totalCost) {
        Map<String, CostBucketVO> merged = new LinkedHashMap<>();
        Map<String, CostServiceImpl.Totals> totalsByKey = new LinkedHashMap<>();
        for (CostSpanGroupVO row : rows) {
            // 例如没有归属会话的执行：归到"未关联会话"一项，不让它从合计里消失
            String key = keyOf.apply(row) != null ? keyOf.apply(row) : "";
            totalsByKey.computeIfAbsent(key, k -> new CostServiceImpl.Totals()).add(row);
            CostBucketVO bucket = merged.computeIfAbsent(key, k -> {
                CostBucketVO created = new CostBucketVO();
                created.setKey(key);
                created.setName(nameOf.apply(row));
                created.setDetail(detailOf.apply(row));
                return created;
            });
            if (bucket.getLastActiveAt() == null
                    || (row.getLastActiveAt() != null && row.getLastActiveAt().isAfter(bucket.getLastActiveAt()))) {
                bucket.setLastActiveAt(row.getLastActiveAt());
            }
        }

        List<CostBucketVO> result = new ArrayList<>();
        for (Map.Entry<String, CostBucketVO> entry : merged.entrySet()) {
            CostBucketVO bucket = entry.getValue();
            CostServiceImpl.Totals totals = totalsByKey.get(entry.getKey());
            bucket.setCalls(totals.calls);
            bucket.setInputTokens(totals.inputTokens);
            bucket.setCachedTokens(totals.cachedTokens);
            bucket.setOutputTokens(totals.outputTokens);
            bucket.setFailures(totals.failures());
            bucket.setDurationMs(totals.durationMs);
            bucket.setInputChars(totals.inputChars);
            bucket.setResultChars(totals.resultChars);
            bucket.setEstTokens(totals.estTokens);
            if (totalCost != null) {
                bucket.setCost(scale4(totals.cost));
                bucket.setPercent(totalCost.signum() > 0
                        ? totals.cost.multiply(BigDecimal.valueOf(100)).divide(totalCost, 2, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO.setScale(2));
            }
            result.add(bucket);
        }

        result.sort(Comparator.comparing(
                        (CostBucketVO bucket) -> orderField.apply(bucket) == null ? BigDecimal.ZERO : orderField.apply(bucket))
                .reversed()
                .thenComparing(CostBucketVO::getKey, Comparator.nullsLast(Comparator.naturalOrder())));
        return result.size() > limit ? new ArrayList<>(result.subList(0, limit)) : result;
    }

    private List<CostSpanGroupVO> select(Long tenantId, LocalDate from, LocalDate to, String dimension, String spanType) {
        return costSpanMapper.selectGrouped(tenantId, from, to, dimension, spanType);
    }

    private static BigDecimal scale4(BigDecimal value) {
        return value.setScale(4, RoundingMode.HALF_UP);
    }

    private static Long currentTenantId() {
        return BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
    }
}
