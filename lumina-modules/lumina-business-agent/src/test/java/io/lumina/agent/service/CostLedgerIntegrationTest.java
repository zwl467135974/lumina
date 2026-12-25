package io.lumina.agent.service;

import io.lumina.agent.BaseIntegrationTest;
import io.lumina.agent.api.vo.CostAttributionVO;
import io.lumina.agent.api.vo.CostBucketVO;
import io.lumina.agent.api.vo.CostSpanVO;
import io.lumina.agent.api.vo.CostSummaryVO;
import io.lumina.agent.api.vo.CostTrendPointVO;
import io.lumina.agent.infrastructure.entity.CostSpanDO;
import io.lumina.agent.infrastructure.entity.ModelPricingDO;
import io.lumina.agent.infrastructure.mapper.CostSpanMapper;
import io.lumina.agent.infrastructure.mapper.ModelPricingMapper;
import io.lumina.agent.tracing.DbCostSpanSink;
import io.lumina.agent.tracing.TraceContext;
import io.lumina.agent.tracing.TraceStep;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 成本账本集成测试（真实 MySQL）
 *
 * <p>固定住整条链路：步骤 → 计价 → 账本行 → 汇总 / 趋势 / 归因 / 预算读数，口径只有账本这一个；
 * 聚合 SQL 在真实库上能跑、能映射；唯一键兜住重复同步；定价行的缓存价能写能清。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Transactional
class CostLedgerIntegrationTest extends BaseIntegrationTest {

    private static final Long TENANT = 9302L;
    private static final Long AGENT_ID = 7702L;

    @Autowired
    private DbCostSpanSink sink;
    @Autowired
    private CostService costService;
    @Autowired
    private CostLedgerService costLedgerService;
    @Autowired
    private CostSpanMapper costSpanMapper;
    @Autowired
    private ModelPricingMapper modelPricingMapper;

    @BeforeEach
    void setUp() {
        BaseContext.setTenantId(TENANT);
        BaseContext.setUserId(TENANT);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private void pricing(String provider, String model, String cached) {
        ModelPricingDO pricing = new ModelPricingDO();
        pricing.setProvider(provider);
        pricing.setModelName(model);
        pricing.setInputPrice(new BigDecimal("0.010000"));
        pricing.setCachedPrice(cached != null ? new BigDecimal(cached) : null);
        pricing.setOutputPrice(new BigDecimal("0.030000"));
        pricing.setCurrency("CNY");
        pricing.setIsActive(1);
        modelPricingMapper.insert(pricing);
    }

    /** 给一步填上模型调用的归因与用量（步骤由 ctx.newStep 建出，带执行内的序号） */
    private static void reasoning(TraceStep step, int input, int cached, int output, String actorType, String actor,
                                  String provider, String model) {
        step.setType("REASONING");
        step.setPromptTokens(input);
        step.setCachedTokens(cached > 0 ? cached : null);
        step.setCompletionTokens(output);
        step.setActorType(actorType);
        step.setActor(actor);
        step.setProvider(provider);
        step.setModel(model);
    }

    private TraceContext execution(String conversationUuid) {
        TraceContext ctx = new TraceContext();
        ctx.setAgentName("账本测试");
        ctx.setAgentType("MultiAgent");
        ctx.setAgentId(AGENT_ID);
        ctx.setTenantId(TENANT);
        ctx.setCreateBy(TENANT);
        ctx.setConversationUuid(conversationUuid);
        ctx.setTaskUuid("task-ledger-1");
        // 主 Agent 一次（有缓存命中）、专家一次、一个没配定价的模型一次、一次工具调用、一次检索（不进账本）
        TraceStep main = ctx.newStep("REASONING", "LLM 推理");
        reasoning(main, 1000, 600, 500, TraceStep.ACTOR_MAIN, "账本测试", "ledger-test", "m-a");
        ctx.addStep(main);
        TraceStep expert = ctx.newStep("REASONING", "LLM 推理");
        reasoning(expert, 2000, 0, 100, TraceStep.ACTOR_SUB_AGENT, "市场专家", "ledger-test", "m-a");
        ctx.addStep(expert);
        TraceStep unknownModel = ctx.newStep("REASONING", "LLM 推理");
        reasoning(unknownModel, 100, 0, 10, TraceStep.ACTOR_MAIN, "账本测试", "ledger-unknown", "ghost");
        ctx.addStep(unknownModel);
        TraceStep tool = ctx.newStep("TOOL_CALL", "工具: webSearch");
        tool.setToolName("webSearch");
        tool.setActorType(TraceStep.ACTOR_SUB_AGENT);
        tool.setActor("市场专家");
        tool.setOutput("结果");
        tool.setOutputChars(3000);
        tool.setInputChars(20);
        tool.setSuccess(true);
        ctx.addStep(tool);
        ctx.addStep(ctx.newStep("RETRIEVAL", "RAG 检索"));
        return ctx;
    }

    @Test
    void stepsBecomeLedgerRowsAndEveryReadUsesThem() {
        pricing("ledger-test", "m-a", "0.001");
        TraceContext ctx = execution("conv-ledger-1");
        sink.sync(ctx);
        // 重复同步幂等
        sink.sync(ctx);

        List<CostSpanDO> rows = costSpanMapper.selectByTraceUuid(ctx.getTraceUuid());
        assertThat(rows).extracting(CostSpanDO::getSeq).containsExactly(1, 2, 3, 4);
        // 主 Agent：未命中 400 × 0.010 + 命中 600 × 0.001 + 输出 500 × 0.030 = 0.0046 + 0.015
        assertThat(rows.get(0).getCost()).isEqualByComparingTo("0.019600");
        assertThat(rows.get(0).getCachedPrice()).isEqualByComparingTo("0.001");
        assertThat(rows.get(0).getPricingSource()).isEqualTo(CostSpanDO.PRICING_MATCHED);
        assertThat(rows.get(0).getCallerType()).isEqualTo(CostSpanDO.CALLER_MAIN);
        assertThat(rows.get(0).getTenantId()).isEqualTo(TENANT);
        // 专家：2000 × 0.010 + 100 × 0.030 = 0.023
        assertThat(rows.get(1).getCost()).isEqualByComparingTo("0.023000");
        assertThat(rows.get(1).getCallerType()).isEqualTo(CostSpanDO.CALLER_SUB_AGENT);
        assertThat(rows.get(1).getCallerName()).isEqualTo("市场专家");
        // 没配定价的模型走 default 兜底行（种子 0.002 / 0.006）：100 × 0.002 + 10 × 0.006 = 0.00026
        assertThat(rows.get(2).getPricingSource()).isEqualTo(CostSpanDO.PRICING_DEFAULT);
        assertThat(rows.get(2).getCost()).isEqualByComparingTo("0.000260");
        // 工具调用：没有费用
        assertThat(rows.get(3).getSpanType()).isEqualTo("TOOL");
        assertThat(rows.get(3).getEstTokens()).isPositive();
        assertThat(rows.get(3).getCost()).isEqualByComparingTo("0");
        // 只看得到本租户的明细：别的租户的执行查不到
        CostSpanDO foreign = new CostSpanDO();
        foreign.setTraceUuid("foreign-ledger");
        foreign.setSeq(1);
        foreign.setSpanType("MODEL");
        foreign.setCallerType(CostSpanDO.CALLER_MAIN);
        foreign.setAgentId(AGENT_ID);
        foreign.setInputTokens(9);
        foreign.setOutputTokens(9);
        foreign.setSuccess(1);
        foreign.setCost(new BigDecimal("9"));
        foreign.setPricingSource(CostSpanDO.PRICING_FALLBACK);
        foreign.setCostDate(LocalDate.now());
        foreign.setTenantId(TENANT + 1);
        foreign.setCreateTime(LocalDateTime.now());
        costSpanMapper.insert(foreign);
        assertThat(costSpanMapper.selectByTraceUuid("foreign-ledger")).isEmpty();

        BigDecimal total = new BigDecimal("0.019600").add(new BigDecimal("0.023000")).add(new BigDecimal("0.000260"));
        // 对外金额统一保留 4 位小数（0.04286 → 0.0429）
        BigDecimal shown = total.setScale(4, java.math.RoundingMode.HALF_UP);

        CostSummaryVO summary = costService.getTenantCostSummary(30);
        assertThat(summary.getModelCalls()).isEqualTo(3L);
        assertThat(summary.getToolCalls()).isEqualTo(1L);
        assertThat(summary.getTraceCount()).isEqualTo(1L);
        assertThat(summary.getCachedTokens()).isEqualTo(600L);
        assertThat(summary.getTotalCost()).isEqualByComparingTo(shown);
        assertThat(summary.getDefaultPricedCalls()).isEqualTo(1L);
        assertThat(summary.getTopAgents()).hasSize(1);
        assertThat(summary.getTopAgents().get(0).getAgentId()).isEqualTo(AGENT_ID);

        List<CostTrendPointVO> trend = costService.getCostTrend(7);
        assertThat(trend).hasSize(7);
        assertThat(trend.get(6).getDate()).isEqualTo(LocalDate.now());
        assertThat(trend.get(6).getCost()).isEqualByComparingTo(shown);
        assertThat(trend.get(0).getCost()).isEqualByComparingTo("0");

        CostAttributionVO attribution = costLedgerService.getAttribution(30, 10);
        assertThat(attribution.getTotalCost()).isEqualByComparingTo(shown);
        assertThat(attribution.getTraces()).isEqualTo(1L);
        assertThat(attribution.getByActorType()).extracting(CostBucketVO::getKey)
                .containsExactly("SUB_AGENT", "MAIN");
        assertThat(attribution.getBySubAgent()).hasSize(1);
        assertThat(attribution.getBySubAgent().get(0).getName()).isEqualTo("市场专家");
        // 0.023 / 0.04286 = 53.66%
        assertThat(attribution.getBySubAgent().get(0).getPercent()).isEqualByComparingTo("53.66");
        assertThat(attribution.getByModel()).extracting(CostBucketVO::getKey)
                .containsExactly("ledger-test/m-a", "ledger-unknown/ghost");
        assertThat(attribution.getByAgent()).hasSize(1);
        assertThat(attribution.getByConversation()).hasSize(1);
        assertThat(attribution.getByConversation().get(0).getKey()).isEqualTo("conv-ledger-1");
        assertThat(attribution.getByTool()).hasSize(1);
        assertThat(attribution.getByTool().get(0).getKey()).isEqualTo("webSearch");
        assertThat(attribution.getByTool().get(0).getCost()).isNull();

        // 预算读数：同一个口径（账本里的计价快照求和）
        assertThat(costService.sumLedgerCost(TENANT, LocalDate.now(), AGENT_ID, null, null)).isEqualByComparingTo(shown);
        assertThat(costService.sumLedgerCost(TENANT, LocalDate.now(), null, TENANT, null)).isEqualByComparingTo(shown);
        assertThat(costService.sumLedgerCost(TENANT, LocalDate.now(), null, null, "conv-ledger-1")).isEqualByComparingTo(shown);
        assertThat(costService.sumLedgerCost(TENANT, LocalDate.now(), null, null, "conv-other")).isEqualByComparingTo("0");
        assertThat(costService.sumLedgerCost(TENANT, LocalDate.now().plusDays(1), AGENT_ID, null, null))
                .isEqualByComparingTo("0");

        List<CostSpanVO> spans = costLedgerService.listSpans(ctx.getTraceUuid());
        assertThat(spans).hasSize(4);
        assertThat(spans.get(1).getCallerName()).isEqualTo("市场专家");
        assertThat(spans.get(1).getCost()).isEqualByComparingTo("0.02300000");
    }

    @Test
    void uniqueKeyRejectsTheSameStepTwice() {
        CostSpanDO row = new CostSpanDO();
        row.setTraceUuid("dup-ledger");
        row.setSeq(1);
        row.setSpanType("MODEL");
        row.setCallerType(CostSpanDO.CALLER_MAIN);
        row.setInputTokens(1);
        row.setOutputTokens(1);
        row.setSuccess(1);
        row.setCost(BigDecimal.ZERO);
        row.setPricingSource(CostSpanDO.PRICING_FALLBACK);
        row.setCostDate(LocalDate.now());
        row.setTenantId(TENANT);
        row.setCreateTime(LocalDateTime.now());
        costSpanMapper.insert(row);

        assertThatThrownBy(() -> costSpanMapper.insert(row)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void cleanupKeepsRowsInsideTheRetentionWindow() {
        sink.sync(execution("conv-ledger-2"));

        assertThat(costLedgerService.cleanupExpired(100_000)).isZero();
        // 3 次模型调用 + 1 次工具调用都还在——只数本租户的：这张表是本次启动时迁移刚建的，
        // 租户隔离对"建表晚于启动检测"的表同样生效
        assertThat(costSpanMapper.selectCount(null)).isEqualTo(4L);
    }

    @Test
    void cachedPriceOnPricingRowIsWrittenAndCanBeCleared() {
        pricing("ledger-cache", "m-c", "0.0015");
        ModelPricingDO inserted = modelPricingMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ModelPricingDO>()
                        .eq(ModelPricingDO::getProvider, "ledger-cache"));
        assertThat(inserted.getCachedPrice()).isEqualByComparingTo("0.0015");
        assertThat(costService.quote("ledger-cache", "m-c").cachedPrice()).isEqualByComparingTo("0.0015");

        // 更新时不传缓存价 = 改回按输入价计
        inserted.setCachedPrice(null);
        modelPricingMapper.updateById(inserted);
        ModelPricingDO reloaded = modelPricingMapper.selectById(inserted.getId());
        assertThat(reloaded.getCachedPrice()).isNull();
        assertThat(costService.quote("ledger-cache", "m-c").cachedPrice()).isEqualByComparingTo("0.010");
    }
}
