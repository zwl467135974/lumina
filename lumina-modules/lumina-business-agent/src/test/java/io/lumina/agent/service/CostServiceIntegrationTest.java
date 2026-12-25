package io.lumina.agent.service;

import io.lumina.agent.BaseIntegrationTest;
import io.lumina.agent.api.vo.CostSummaryVO;
import io.lumina.agent.api.vo.CostTrendPointVO;
import io.lumina.agent.infrastructure.entity.ModelPricingDO;
import io.lumina.agent.infrastructure.mapper.ModelPricingMapper;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CostService 集成测试
 *
 * <p>验证 pricing fallback 链(精确匹配 → default → 硬编码)、缓存价计价，以及汇总与趋势读成本账本。
 * 账本的完整链路见 {@link CostLedgerIntegrationTest}。
 *
 * @author Lumina Team
 * @since 3.1.0
 */
@Transactional
class CostServiceIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private CostService costService;

    @Autowired
    private ModelPricingMapper modelPricingMapper;

    private static final Long TENANT_ID = 9301L;

    @BeforeEach
    void setUp() {
        BaseContext.setTenantId(TENANT_ID);
        BaseContext.setUserId(TENANT_ID);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    @Test
    void calculateCostExactMatch() {
        // 插入精确匹配的定价
        ModelPricingDO pricing = new ModelPricingDO();
        pricing.setProvider("test-provider");
        pricing.setModelName("test-model");
        pricing.setInputPrice(new BigDecimal("0.010000"));
        pricing.setOutputPrice(new BigDecimal("0.030000"));
        pricing.setCurrency("CNY");
        pricing.setIsActive(1);
        modelPricingMapper.insert(pricing);

        // 1000/1000 × 0.01 + 500/1000 × 0.03 = 0.01 + 0.015 = 0.025
        BigDecimal cost = costService.calculateCost("test-provider", "test-model", 1000, 500);

        assertThat(cost).isEqualByComparingTo(new BigDecimal("0.025000"));
    }

    @Test
    void calculateCostFallbackToDefault() {
        // V11 种子数据有 default/default = 0.002/0.006
        // 不存在的 provider+model 应 fallback 到 default
        BigDecimal cost = costService.calculateCost("nonexistent-provider", "nonexistent-model", 1000, 1000);

        // 1000/1000 × 0.002 + 1000/1000 × 0.006 = 0.002 + 0.006 = 0.008
        assertThat(cost).isEqualByComparingTo(new BigDecimal("0.008000"));
    }

    @Test
    void calculateCostWithZeroTokens() {
        BigDecimal cost = costService.calculateCost("default", "default", 0, 0);
        assertThat(cost).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void getTenantCostSummaryReadsTheLedger() {
        // 该租户账本里没有明细（事务回滚保证隔离），汇总应返回零值结构
        CostSummaryVO summary = costService.getTenantCostSummary(30);

        assertThat(summary).isNotNull();
        assertThat(summary.getModelCalls()).isZero();
        assertThat(summary.getTotalTokens()).isZero();
        assertThat(summary.getTotalCost()).isEqualByComparingTo("0.0000");
        assertThat(summary.getTopAgents()).isEmpty();
        assertThat(summary.getFromDate()).isEqualTo(LocalDate.now().minusDays(29));
    }

    @Test
    void getCostTrendReturnsOnePointPerDay() {
        // 查询最近 7 天趋势：没有消耗也是每天一个 0 的点
        List<CostTrendPointVO> trend = costService.getCostTrend(7);

        assertThat(trend).hasSize(7);
        assertThat(trend.get(6).getDate()).isEqualTo(LocalDate.now());
        assertThat(trend.get(6).getCost()).isEqualByComparingTo("0");
    }

    @Test
    void cachedTokensArePricedByTheCachedPriceWhenConfigured() {
        ModelPricingDO pricing = new ModelPricingDO();
        pricing.setProvider("test-provider");
        pricing.setModelName("cached-model");
        pricing.setInputPrice(new BigDecimal("0.010000"));
        pricing.setCachedPrice(new BigDecimal("0.001000"));
        pricing.setOutputPrice(new BigDecimal("0.030000"));
        pricing.setCurrency("CNY");
        pricing.setIsActive(1);
        modelPricingMapper.insert(pricing);

        // 输入 1000（600 缓存命中）: 400 × 0.01 + 600 × 0.001；输出 500 × 0.03 = 0.0046 + 0.015
        BigDecimal cost = costService.calculateCost(costService.quote("test-provider", "cached-model"), 1000, 600, 500);

        assertThat(cost).isEqualByComparingTo(new BigDecimal("0.019600"));
    }
}
