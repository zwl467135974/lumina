package io.lumina.agent.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.lumina.agent.api.vo.CostSpanGroupVO;
import io.lumina.agent.api.vo.CostSummaryVO;
import io.lumina.agent.api.vo.CostTrendPointVO;
import io.lumina.agent.infrastructure.entity.CostSpanDO;
import io.lumina.agent.infrastructure.entity.ModelPricingDO;
import io.lumina.agent.infrastructure.mapper.CostSpanMapper;
import io.lumina.agent.infrastructure.mapper.ModelPricingMapper;
import io.lumina.agent.service.CostService;
import io.lumina.common.core.BaseContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 成本计算服务实现
 *
 * <p>汇总与趋势读成本账本（每一次模型调用 / 工具调用一行，带计价快照）：会话里的执行、异步任务、内部 LLM 调用、
 * 子 Agent 的模型调用都在里面，不分成败。此前只对"已完成的异步任务"现算，其余消耗不进成本与预算。
 *
 * @author Lumina Team
 * @since 2.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CostServiceImpl implements CostService {

    private static final BigDecimal TOKENS_PER_THOUSAND = new BigDecimal("1000");

    /** 连 default 兜底行都没有时的内置价（与最初的默认定价一致） */
    private static final BigDecimal FALLBACK_INPUT_PRICE = new BigDecimal("0.002000");
    private static final BigDecimal FALLBACK_OUTPUT_PRICE = new BigDecimal("0.006000");

    /** 不限天数时的起点 */
    static final LocalDate ALL_TIME_START = LocalDate.of(2000, 1, 1);

    private static final int MAX_DAYS = 365;
    private static final int TOP_AGENTS = 10;

    private static final String SPAN_MODEL = "MODEL";
    private static final String SPAN_TOOL = "TOOL";

    private final ModelPricingMapper modelPricingMapper;
    private final CostSpanMapper costSpanMapper;

    @Override
    public BigDecimal calculateCost(String provider, String modelName, int promptTokens, int completionTokens) {
        return calculateCost(quote(provider, modelName), promptTokens, 0, completionTokens);
    }

    @Override
    public Quote quote(String provider, String modelName) {
        String providerKey = provider != null ? provider : "default";
        String modelKey = modelName != null ? modelName : "default";

        // 没记模型信息的（协议与模型都是 default）不算"按模型定价"：它命中的就是兜底行
        boolean unknownModel = "default".equals(providerKey) && "default".equals(modelKey);
        ModelPricingDO pricing = unknownModel ? null : findActivePricing(providerKey, modelKey);
        if (pricing != null) {
            return toQuote(providerKey, modelKey, pricing, CostSpanDO.PRICING_MATCHED);
        }
        ModelPricingDO defaultPricing = findActivePricing("default", "default");
        if (defaultPricing != null) {
            return toQuote(providerKey, modelKey, defaultPricing, CostSpanDO.PRICING_DEFAULT);
        }
        log.warn("未找到模型价格配置，使用硬编码默认值: provider={}, model={}", providerKey, modelKey);
        return new Quote(providerKey, modelKey, FALLBACK_INPUT_PRICE, FALLBACK_INPUT_PRICE,
                FALLBACK_OUTPUT_PRICE, CostSpanDO.PRICING_FALLBACK);
    }

    @Override
    public BigDecimal calculateCost(Quote quote, int inputTokens, int cachedTokens, int outputTokens) {
        int input = Math.max(0, inputTokens);
        int cached = Math.max(0, Math.min(cachedTokens, input));
        int output = Math.max(0, outputTokens);

        BigDecimal inputCost = quote.inputPrice()
                .multiply(BigDecimal.valueOf(input - cached))
                .divide(TOKENS_PER_THOUSAND, 6, RoundingMode.HALF_UP);
        BigDecimal cachedCost = quote.cachedPrice()
                .multiply(BigDecimal.valueOf(cached))
                .divide(TOKENS_PER_THOUSAND, 6, RoundingMode.HALF_UP);
        BigDecimal outputCost = quote.outputPrice()
                .multiply(BigDecimal.valueOf(output))
                .divide(TOKENS_PER_THOUSAND, 6, RoundingMode.HALF_UP);

        return inputCost.add(cachedCost).add(outputCost).setScale(6, RoundingMode.HALF_UP);
    }

    @Override
    public CostSummaryVO getTenantCostSummary(Integer days) {
        LocalDate to = LocalDate.now();
        LocalDate from = days == null || days <= 0 ? ALL_TIME_START : to.minusDays(effectiveDays(days) - 1L);
        Long tenantId = currentTenantId();

        Totals model = totalsOf(costSpanMapper.selectGrouped(tenantId, from, to, "model", SPAN_MODEL));
        Totals tool = totalsOf(costSpanMapper.selectGrouped(tenantId, from, to, "tool", SPAN_TOOL));

        // 费用最高的 Agent
        Map<String, CostSummaryVO.AgentCostVO> agents = new HashMap<>();
        for (CostSpanGroupVO row : costSpanMapper.selectGrouped(tenantId, from, to, "agent", SPAN_MODEL)) {
            String key = row.getAgentId() + "/" + row.getAgentName();
            CostSummaryVO.AgentCostVO agent = agents.computeIfAbsent(key, k -> {
                CostSummaryVO.AgentCostVO created = new CostSummaryVO.AgentCostVO();
                created.setAgentId(row.getAgentId());
                created.setAgentName(row.getAgentName());
                created.setTokens(0L);
                created.setCost(BigDecimal.ZERO);
                return created;
            });
            agent.setTokens(agent.getTokens() + nz(row.getInputTokens()) + nz(row.getOutputTokens()));
            agent.setCost(agent.getCost().add(nzCost(row.getCost())));
        }
        List<CostSummaryVO.AgentCostVO> topAgents = agents.values().stream()
                .sorted((a, b) -> b.getCost().compareTo(a.getCost()))
                .limit(TOP_AGENTS)
                .map(agent -> {
                    agent.setCost(agent.getCost().setScale(4, RoundingMode.HALF_UP));
                    return agent;
                })
                .toList();

        CostSummaryVO summary = new CostSummaryVO();
        if (!ALL_TIME_START.equals(from)) {
            summary.setFromDate(from);
            summary.setToDate(to);
        }
        summary.setCurrency("CNY");
        summary.setTraceCount(costSpanMapper.countTraces(tenantId, from, to));
        summary.setModelCalls(model.calls);
        summary.setToolCalls(tool.calls);
        summary.setTotalPromptTokens(model.inputTokens);
        summary.setCachedTokens(model.cachedTokens);
        summary.setTotalCompletionTokens(model.outputTokens);
        summary.setTotalTokens(model.inputTokens + model.outputTokens);
        summary.setTotalCost(model.cost.setScale(4, RoundingMode.HALF_UP));
        summary.setFallbackPricedCalls(model.fallbackCalls);
        summary.setDefaultPricedCalls(model.defaultCalls);
        summary.setTopAgents(topAgents);
        return summary;
    }

    @Override
    public List<CostTrendPointVO> getCostTrend(int days) {
        LocalDate to = LocalDate.now();
        LocalDate from = to.minusDays(effectiveDays(days) - 1L);
        Long tenantId = currentTenantId();

        Map<LocalDate, Totals> daily = new HashMap<>();
        for (CostSpanGroupVO row : costSpanMapper.selectGrouped(tenantId, from, to, "model", SPAN_MODEL)) {
            daily.computeIfAbsent(row.getCostDate(), k -> new Totals()).add(row);
        }

        // 没有消耗的日子也给出一个点：趋势图的时间轴不缺天
        List<CostTrendPointVO> result = new ArrayList<>();
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            Totals totals = daily.getOrDefault(date, new Totals());
            result.add(new CostTrendPointVO(date, totals.calls, totals.inputTokens, totals.outputTokens,
                    totals.inputTokens + totals.outputTokens, totals.cost.setScale(4, RoundingMode.HALF_UP)));
        }
        return result;
    }

    @Override
    public BigDecimal sumLedgerCost(Long tenantId, LocalDate fromDate, Long agentId, Long userId,
                                    String conversationUuid) {
        BigDecimal cost = costSpanMapper.sumCost(tenantId, fromDate, agentId, userId, conversationUuid);
        return (cost != null ? cost : BigDecimal.ZERO).setScale(4, RoundingMode.HALF_UP);
    }

    /** 账本行累加器：跨天、跨计价来源合并 */
    static Totals totalsOf(List<CostSpanGroupVO> rows) {
        Totals totals = new Totals();
        for (CostSpanGroupVO row : rows) {
            totals.add(row);
        }
        return totals;
    }

    /** 一组账本行的合计（calls / token / 费用 / 计价来源分布） */
    static final class Totals {
        long calls;
        long inputTokens;
        long cachedTokens;
        long outputTokens;
        long successCalls;
        long durationMs;
        long inputChars;
        long resultChars;
        long estTokens;
        BigDecimal cost = BigDecimal.ZERO;
        long fallbackCalls;
        long defaultCalls;

        void add(CostSpanGroupVO row) {
            calls += nz(row.getCalls());
            inputTokens += nz(row.getInputTokens());
            cachedTokens += nz(row.getCachedTokens());
            outputTokens += nz(row.getOutputTokens());
            successCalls += nz(row.getSuccessCalls());
            durationMs += nz(row.getDurationMs());
            inputChars += nz(row.getInputChars());
            resultChars += nz(row.getResultChars());
            estTokens += nz(row.getEstTokens());
            cost = cost.add(nzCost(row.getCost()));
            if (CostSpanDO.PRICING_FALLBACK.equals(row.getPricingSource())) {
                fallbackCalls += nz(row.getCalls());
            } else if (CostSpanDO.PRICING_DEFAULT.equals(row.getPricingSource())) {
                defaultCalls += nz(row.getCalls());
            }
        }

        long failures() {
            return Math.max(0, calls - successCalls);
        }
    }

    private static Quote toQuote(String provider, String modelName, ModelPricingDO pricing, String source) {
        // 没单独配缓存价：缓存命中按输入价计（与引入缓存价之前的口径一致）
        BigDecimal cachedPrice = pricing.getCachedPrice() != null ? pricing.getCachedPrice() : pricing.getInputPrice();
        return new Quote(provider, modelName, pricing.getInputPrice(), cachedPrice, pricing.getOutputPrice(), source);
    }

    private ModelPricingDO findActivePricing(String provider, String modelName) {
        LambdaQueryWrapper<ModelPricingDO> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(ModelPricingDO::getProvider, provider);
        wrapper.eq(ModelPricingDO::getModelName, modelName);
        wrapper.eq(ModelPricingDO::getIsActive, 1);
        wrapper.last("LIMIT 1");
        return modelPricingMapper.selectOne(wrapper);
    }

    /** 天数收敛到 [1, 365] */
    static int effectiveDays(int days) {
        return Math.max(1, Math.min(days, MAX_DAYS));
    }

    private static Long currentTenantId() {
        return BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
    }

    private static long nz(Long value) {
        return value != null ? value : 0L;
    }

    private static BigDecimal nzCost(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }
}
