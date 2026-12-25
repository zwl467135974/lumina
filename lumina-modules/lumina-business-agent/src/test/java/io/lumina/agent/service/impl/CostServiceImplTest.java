package io.lumina.agent.service.impl;

import io.lumina.agent.api.vo.CostSpanGroupVO;
import io.lumina.agent.api.vo.CostSummaryVO;
import io.lumina.agent.api.vo.CostTrendPointVO;
import io.lumina.agent.infrastructure.entity.CostSpanDO;
import io.lumina.agent.infrastructure.entity.ModelPricingDO;
import io.lumina.agent.infrastructure.mapper.CostSpanMapper;
import io.lumina.agent.infrastructure.mapper.ModelPricingMapper;
import io.lumina.agent.service.CostService;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CostServiceImpl 单元测试
 *
 * <p>固定住：查价链（精确匹配 → default 兜底 → 内置价）与计价来源；缓存命中按缓存价计；
 * 汇总与趋势读成本账本的分组行，跨天、跨计价来源合并，不分成败与执行方式。
 *
 * @author Lumina Team
 * @since 2.0.0
 */
@ExtendWith(MockitoExtension.class)
class CostServiceImplTest {

    @InjectMocks
    private CostServiceImpl costService;

    @Mock
    private ModelPricingMapper modelPricingMapper;

    @Mock
    private CostSpanMapper costSpanMapper;

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static ModelPricingDO pricing(String input, String cached, String output) {
        ModelPricingDO pricing = new ModelPricingDO();
        pricing.setInputPrice(new BigDecimal(input));
        pricing.setCachedPrice(cached != null ? new BigDecimal(cached) : null);
        pricing.setOutputPrice(new BigDecimal(output));
        return pricing;
    }

    private static ModelPricingDO defaultPricing() {
        return pricing("0.002", null, "0.006");
    }

    /** 账本的一行分组结果（一天 × 一个分组 × 一种计价来源） */
    private static CostSpanGroupVO row(String date, String source, long calls, long input, long cached,
                                       long output, String cost) {
        CostSpanGroupVO row = new CostSpanGroupVO();
        row.setCostDate(LocalDate.parse(date));
        row.setPricingSource(source);
        row.setCalls(calls);
        row.setInputTokens(input);
        row.setCachedTokens(cached);
        row.setOutputTokens(output);
        row.setSuccessCalls(calls);
        row.setCost(new BigDecimal(cost));
        return row;
    }

    private static CostSpanGroupVO agentRow(Long agentId, String name, String cost) {
        CostSpanGroupVO row = row("2026-12-24", CostSpanDO.PRICING_MATCHED, 1, 100, 0, 10, cost);
        row.setAgentId(agentId);
        row.setAgentName(name);
        return row;
    }

    @Test
    void calculateCostWithExactPricing() {
        when(modelPricingMapper.selectOne(any())).thenReturn(pricing("0.001", null, "0.002"));

        BigDecimal cost = costService.calculateCost("deepseek", "deepseek-chat", 1000, 500);

        // 1000/1000 * 0.001 + 500/1000 * 0.002 = 0.001 + 0.001 = 0.002
        assertThat(cost).isEqualByComparingTo(new BigDecimal("0.002000"));
    }

    @Test
    void calculateCostFallsBackToDefaultRow() {
        when(modelPricingMapper.selectOne(any())).thenReturn(null, defaultPricing());

        CostService.Quote quote = costService.quote("unknown", "unknown-model");

        assertThat(quote.source()).isEqualTo(CostSpanDO.PRICING_DEFAULT);
        // 2000/1000 * 0.002 + 1000/1000 * 0.006 = 0.004 + 0.006 = 0.010
        assertThat(costService.calculateCost(quote, 2000, 0, 1000)).isEqualByComparingTo(new BigDecimal("0.010000"));
    }

    @Test
    void calculateCostFallsBackToHardcodedWhenNoDefaultRow() {
        when(modelPricingMapper.selectOne(any())).thenReturn(null);

        CostService.Quote quote = costService.quote("unknown", "unknown-model");

        assertThat(quote.source()).isEqualTo(CostSpanDO.PRICING_FALLBACK);
        assertThat(quote.inputPrice()).isEqualByComparingTo("0.002");
        assertThat(quote.outputPrice()).isEqualByComparingTo("0.006");
    }

    @Test
    void missingModelIdentityIsPricedByTheDefaultRowNotByModel() {
        // 没记模型信息的调用：协议与模型都是 default，命中的是兜底行——不能标成"按模型定价"
        when(modelPricingMapper.selectOne(any())).thenReturn(defaultPricing());

        CostService.Quote quote = costService.quote(null, null);

        assertThat(quote.source()).isEqualTo(CostSpanDO.PRICING_DEFAULT);
    }

    @Test
    void cachedTokensAreBilledAtCachedPrice() {
        when(modelPricingMapper.selectOne(any())).thenReturn(pricing("0.010", "0.001", "0.030"));

        CostService.Quote quote = costService.quote("test-provider", "test-model");

        // 输入 1000（其中 600 缓存命中）× : 未命中 400 × 0.010 + 命中 600 × 0.001；输出 500 × 0.030
        // = (4 + 0.6) / 1000 + 15 / 1000 = 0.0046 + 0.015 = 0.0196
        assertThat(quote.cachedPrice()).isEqualByComparingTo("0.001");
        assertThat(costService.calculateCost(quote, 1000, 600, 500)).isEqualByComparingTo(new BigDecimal("0.019600"));
    }

    @Test
    void missingCachedPriceMeansCachedTokensCostTheInputPrice() {
        when(modelPricingMapper.selectOne(any())).thenReturn(pricing("0.010", null, "0.030"));

        CostService.Quote quote = costService.quote("p", "m");

        assertThat(quote.cachedPrice()).isEqualByComparingTo("0.010");
        assertThat(costService.calculateCost(quote, 1000, 600, 500)).isEqualByComparingTo(new BigDecimal("0.025000"));
    }

    @Test
    void cachedTokensCannotExceedInputTokens() {
        CostService.Quote quote = new CostService.Quote("p", "m", new BigDecimal("0.010"),
                new BigDecimal("0.001"), new BigDecimal("0.030"), CostSpanDO.PRICING_MATCHED);

        // 缓存 1500 > 输入 1000：按 1000 计，未命中部分不出现负数
        assertThat(costService.calculateCost(quote, 1000, 1500, 0)).isEqualByComparingTo(new BigDecimal("0.001000"));
    }

    @Test
    void summaryAggregatesLedgerRowsAcrossDaysAndPricingSources() {
        BaseContext.setTenantId(1L);
        when(costSpanMapper.selectGrouped(eq(1L), any(), any(), eq("model"), eq("MODEL"))).thenReturn(List.of(
                row("2026-12-24", CostSpanDO.PRICING_MATCHED, 3, 1000, 400, 100, "0.030000"),
                row("2026-12-24", CostSpanDO.PRICING_DEFAULT, 1, 500, 100, 200, "0.002200"),
                row("2026-12-23", CostSpanDO.PRICING_FALLBACK, 1, 100, 0, 50, "0.000500")));
        CostSpanGroupVO toolRow = row("2026-12-24", CostSpanDO.PRICING_NOT_APPLICABLE, 7, 0, 0, 0, "0");
        when(costSpanMapper.selectGrouped(eq(1L), any(), any(), eq("tool"), eq("TOOL"))).thenReturn(List.of(toolRow));
        when(costSpanMapper.selectGrouped(eq(1L), any(), any(), eq("agent"), eq("MODEL"))).thenReturn(List.of(
                agentRow(20L, "乙", "0.002200"), agentRow(10L, "甲", "0.030500")));
        when(costSpanMapper.countTraces(eq(1L), any(), any())).thenReturn(12L);

        CostSummaryVO summary = costService.getTenantCostSummary(30);

        assertThat(summary.getModelCalls()).isEqualTo(5L);
        assertThat(summary.getToolCalls()).isEqualTo(7L);
        assertThat(summary.getTraceCount()).isEqualTo(12L);
        assertThat(summary.getTotalPromptTokens()).isEqualTo(1600L);
        assertThat(summary.getCachedTokens()).isEqualTo(500L);
        assertThat(summary.getTotalCompletionTokens()).isEqualTo(350L);
        assertThat(summary.getTotalTokens()).isEqualTo(1950L);
        assertThat(summary.getTotalCost()).isEqualByComparingTo("0.0327");
        assertThat(summary.getFallbackPricedCalls()).isEqualTo(1L);
        assertThat(summary.getCurrency()).isEqualTo("CNY");
        // 费用最高的排前面；token 是输入 + 输出
        assertThat(summary.getTopAgents()).extracting(CostSummaryVO.AgentCostVO::getAgentId).containsExactly(10L, 20L);
        assertThat(summary.getTopAgents().get(0).getTokens()).isEqualTo(110L);
        // 30 天 = 今天在内：起点是 29 天前
        assertThat(summary.getFromDate()).isEqualTo(LocalDate.now().minusDays(29));
        assertThat(summary.getToDate()).isEqualTo(LocalDate.now());
    }

    @Test
    void summaryWithoutDaysCoversAllTime() {
        BaseContext.setTenantId(2L);
        when(costSpanMapper.selectGrouped(eq(2L), any(), any(), eq("model"), eq("MODEL"))).thenReturn(List.of());
        when(costSpanMapper.selectGrouped(eq(2L), any(), any(), eq("tool"), eq("TOOL"))).thenReturn(List.of());
        when(costSpanMapper.selectGrouped(eq(2L), any(), any(), eq("agent"), eq("MODEL"))).thenReturn(List.of());
        when(costSpanMapper.countTraces(eq(2L), any(), any())).thenReturn(0L);

        CostSummaryVO summary = costService.getTenantCostSummary(null);

        assertThat(summary.getFromDate()).isNull();
        assertThat(summary.getToDate()).isNull();
        assertThat(summary.getModelCalls()).isZero();
        assertThat(summary.getTotalTokens()).isZero();
        assertThat(summary.getTotalCost()).isEqualByComparingTo("0.0000");
        assertThat(summary.getTopAgents()).isEmpty();
        verify(costSpanMapper).selectGrouped(eq(2L), eq(CostServiceImpl.ALL_TIME_START), eq(LocalDate.now()),
                eq("model"), eq("MODEL"));
    }

    @Test
    void trendHasOnePointPerDayIncludingDaysWithoutSpend() {
        BaseContext.setTenantId(1L);
        LocalDate today = LocalDate.now();
        CostSpanGroupVO todayRow = row(today.toString(), CostSpanDO.PRICING_MATCHED, 2, 300, 0, 60, "0.001200");
        CostSpanGroupVO earlier = row(today.minusDays(2).toString(), CostSpanDO.PRICING_DEFAULT, 1, 100, 0, 40, "0.000440");
        when(costSpanMapper.selectGrouped(eq(1L), eq(today.minusDays(6)), eq(today), eq("model"), eq("MODEL")))
                .thenReturn(List.of(todayRow, earlier));

        List<CostTrendPointVO> trend = costService.getCostTrend(7);

        assertThat(trend).hasSize(7);
        assertThat(trend.get(6).getDate()).isEqualTo(today);
        assertThat(trend.get(6).getModelCalls()).isEqualTo(2L);
        assertThat(trend.get(6).getTotalTokens()).isEqualTo(360L);
        assertThat(trend.get(6).getCost()).isEqualByComparingTo("0.0012");
        // 对外金额保留 4 位小数：0.000440 → 0.0004
        assertThat(trend.get(4).getCost()).isEqualByComparingTo("0.0004");
        // 没有消耗的日子也给一个 0 的点：时间轴不缺天
        assertThat(trend.get(5).getModelCalls()).isZero();
        assertThat(trend.get(5).getCost()).isEqualByComparingTo("0");
        assertThat(trend.get(0).getDate()).isEqualTo(today.minusDays(6));
    }

    @Test
    void trendClampsDaysToValidRange() {
        BaseContext.setTenantId(0L);
        when(costSpanMapper.selectGrouped(anyLong(), any(), any(), eq("model"), eq("MODEL"))).thenReturn(List.of());

        assertThat(costService.getCostTrend(9999)).hasSize(365);
        assertThat(costService.getCostTrend(0)).hasSize(1);
    }

    @Test
    void sumLedgerCostDelegatesTheScopeAndScalesToFourDecimals() {
        when(costSpanMapper.sumCost(7L, LocalDate.parse("2026-12-01"), 42L, null, "conv-1"))
                .thenReturn(new BigDecimal("1.23456789"));

        BigDecimal cost = costService.sumLedgerCost(7L, LocalDate.parse("2026-12-01"), 42L, null, "conv-1");

        assertThat(cost).isEqualByComparingTo("1.2346");
        verify(costSpanMapper).sumCost(eq(7L), eq(LocalDate.parse("2026-12-01")), eq(42L), isNull(), eq("conv-1"));
    }
}
