package io.lumina.agent.service.impl;

import io.lumina.agent.api.vo.CostAttributionVO;
import io.lumina.agent.api.vo.CostBucketVO;
import io.lumina.agent.api.vo.CostSpanGroupVO;
import io.lumina.agent.infrastructure.entity.CostSpanDO;
import io.lumina.agent.infrastructure.mapper.CostSpanMapper;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * CostLedgerServiceImpl 单元测试
 *
 * <p>固定住：每个维度跨天、跨计价来源合并成一个分组；占比相对模型调用费用；按费用排序取前 N；
 * 没有归属会话的执行并进"未关联"一项不从合计里消失；按子 Agent 分组只取子 Agent 的行；
 * 工具维度按估算占用的上下文排序、没有费用。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class CostLedgerServiceImplTest {

    private static final Long TENANT = 5L;
    private static final List<String> DIMENSIONS =
            List.of("model", "tool", "agent", "conversation", "subAgent", "callerType");

    @InjectMocks
    private CostLedgerServiceImpl costLedgerService;

    @Mock
    private CostSpanMapper costSpanMapper;

    private final Map<String, List<CostSpanGroupVO>> rowsByDimension = new HashMap<>();

    private final LocalDate today = LocalDate.now();

    @BeforeEach
    void setUp() {
        BaseContext.setTenantId(TENANT);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static CostSpanGroupVO row(String date, String source, long calls, long input, long output, String cost) {
        CostSpanGroupVO row = new CostSpanGroupVO();
        row.setCostDate(LocalDate.parse(date));
        row.setPricingSource(source);
        row.setCalls(calls);
        row.setInputTokens(input);
        row.setOutputTokens(output);
        row.setSuccessCalls(calls);
        row.setCost(new BigDecimal(cost));
        return row;
    }

    private static CostSpanGroupVO model(String date, String provider, String model, String source, long calls,
                                         long input, long output, String cost) {
        CostSpanGroupVO row = row(date, source, calls, input, output, cost);
        row.setProvider(provider);
        row.setModelName(model);
        return row;
    }

    private static CostSpanGroupVO agent(Long agentId, String name, String date, String cost) {
        CostSpanGroupVO row = row(date, CostSpanDO.PRICING_MATCHED, 1, 100, 10, cost);
        row.setAgentId(agentId);
        row.setAgentName(name);
        return row;
    }

    private static CostSpanGroupVO tool(String name, String date, long calls, long failures, long resultChars,
                                        long estTokens, LocalDateTime lastActive) {
        CostSpanGroupVO row = row(date, CostSpanDO.PRICING_NOT_APPLICABLE, calls, 0, 0, "0");
        row.setToolName(name);
        row.setSuccessCalls(calls - failures);
        row.setResultChars(resultChars);
        row.setEstTokens(estTokens);
        row.setLastActiveAt(lastActive);
        return row;
    }

    private static CostSpanGroupVO conversation(String uuid, String date, String cost) {
        CostSpanGroupVO row = row(date, CostSpanDO.PRICING_MATCHED, 1, 100, 10, cost);
        row.setConversationUuid(uuid);
        return row;
    }

    private static CostSpanGroupVO subAgent(Long agentId, String name, String agentName, String date, String cost) {
        CostSpanGroupVO row = row(date, CostSpanDO.PRICING_MATCHED, 1, 100, 10, cost);
        row.setAgentId(agentId);
        row.setCallerName(name);
        row.setAgentName(agentName);
        return row;
    }

    private static CostSpanGroupVO callerType(String type, String date, String cost) {
        CostSpanGroupVO row = row(date, CostSpanDO.PRICING_MATCHED, 1, 100, 10, cost);
        row.setCallerType(type);
        return row;
    }

    /** 某个维度的分组行；没给的维度按"没有数据"返回 */
    private void given(String dimension, CostSpanGroupVO... rows) {
        rowsByDimension.put(dimension, List.of(rows));
    }

    /** 六个维度各一次分组查询：最近 30 天（今天在内），模型维度只看 MODEL、工具维度只看 TOOL */
    private void stubEveryDimension() {
        for (String dimension : DIMENSIONS) {
            String spanType = "tool".equals(dimension) ? "TOOL" : "MODEL";
            when(costSpanMapper.selectGrouped(TENANT, today.minusDays(29), today, dimension, spanType))
                    .thenReturn(rowsByDimension.getOrDefault(dimension, List.of()));
        }
        when(costSpanMapper.countTraces(TENANT, today.minusDays(29), today)).thenReturn(9L);
    }

    @Test
    void attributionMergesDaysAndPricingSourcesPerDimension() {
        given("model",
                model("2026-12-24", "openai", "m-a", CostSpanDO.PRICING_MATCHED, 2, 1000, 100, "0.030000"),
                model("2026-12-23", "openai", "m-a", CostSpanDO.PRICING_DEFAULT, 1, 500, 50, "0.005000"),
                model("2026-12-24", "dashscope", "m-b", CostSpanDO.PRICING_MATCHED, 1, 200, 20, "0.015000"));
        given("tool", tool("webSearch", "2026-12-24", 7, 2, 4000, 1000, LocalDateTime.of(2026, 12, 24, 10, 0)));
        given("agent", agent(20L, "乙", "2026-12-24", "0.015000"),
                agent(10L, "甲", "2026-12-24", "0.030000"), agent(10L, "甲", "2026-12-23", "0.005000"));
        given("conversation", conversation("conv-1", "2026-12-24", "0.035000"), conversation(null, "2026-12-24", "0.015000"));
        given("subAgent", subAgent(10L, "市场专家", "甲", "2026-12-24", "0.020000"));
        given("callerType", callerType("MAIN", "2026-12-24", "0.030000"),
                callerType("SUB_AGENT", "2026-12-24", "0.020000"));
        when(costSpanMapper.selectEarliestDate(TENANT)).thenReturn(today.minusDays(3));
        stubEveryDimension();

        CostAttributionVO vo = costLedgerService.getAttribution(30, 10);

        assertThat(vo.getTotalCost()).isEqualByComparingTo("0.0500");
        assertThat(vo.getModelCalls()).isEqualTo(4L);
        assertThat(vo.getToolCalls()).isEqualTo(7L);
        assertThat(vo.getTraces()).isEqualTo(9L);
        assertThat(vo.getInputTokens()).isEqualTo(1700L);
        assertThat(vo.getTotalTokens()).isEqualTo(1870L);
        assertThat(vo.getDefaultPricedCalls()).isEqualTo(1L);
        assertThat(vo.getFallbackPricedCalls()).isZero();
        assertThat(vo.getLedgerSince()).isEqualTo(today.minusDays(3));
        assertThat(vo.getFromDate()).isEqualTo(today.minusDays(29));

        // 模型：同一种模型跨天、跨计价来源合并成一项；按费用排序
        assertThat(vo.getByModel()).hasSize(2);
        assertThat(vo.getByModel().get(0).getKey()).isEqualTo("openai/m-a");
        assertThat(vo.getByModel().get(0).getName()).isEqualTo("m-a");
        assertThat(vo.getByModel().get(0).getDetail()).isEqualTo("openai");
        assertThat(vo.getByModel().get(0).getCalls()).isEqualTo(3L);
        assertThat(vo.getByModel().get(0).getCost()).isEqualByComparingTo("0.0350");
        assertThat(vo.getByModel().get(0).getPercent()).isEqualByComparingTo("70.00");
        assertThat(vo.getByModel().get(1).getPercent()).isEqualByComparingTo("30.00");

        // Agent：费用高的在前
        assertThat(vo.getByAgent()).extracting(CostBucketVO::getName).containsExactly("甲", "乙");
        assertThat(vo.getByAgent().get(0).getCost()).isEqualByComparingTo("0.0350");

        // 没有归属会话的执行并进 key 为空串的一项
        assertThat(vo.getByConversation()).hasSize(2);
        assertThat(vo.getByConversation()).extracting(CostBucketVO::getKey).containsExactly("conv-1", "");
        assertThat(vo.getByConversation().get(1).getCost()).isEqualByComparingTo("0.0150");

        // 子 Agent：名称 + 所属 Agent
        assertThat(vo.getBySubAgent()).hasSize(1);
        assertThat(vo.getBySubAgent().get(0).getName()).isEqualTo("市场专家");
        assertThat(vo.getBySubAgent().get(0).getDetail()).isEqualTo("甲");

        assertThat(vo.getByActorType()).extracting(CostBucketVO::getKey).containsExactly("MAIN", "SUB_AGENT");

        // 工具：没有费用与占比，给的是次数、失败数与估算占用的上下文
        CostBucketVO tool = vo.getByTool().get(0);
        assertThat(tool.getKey()).isEqualTo("webSearch");
        assertThat(tool.getCalls()).isEqualTo(7L);
        assertThat(tool.getFailures()).isEqualTo(2L);
        assertThat(tool.getResultChars()).isEqualTo(4000L);
        assertThat(tool.getEstTokens()).isEqualTo(1000L);
        assertThat(tool.getCost()).isNull();
        assertThat(tool.getPercent()).isNull();
        assertThat(tool.getLastActiveAt()).isEqualTo(LocalDateTime.of(2026, 12, 24, 10, 0));

        // 按子 Agent 分组时 SQL 只取子 Agent 的行（主 Agent 的行不记调用者名称，不限定会多出一项"没有名字"）
        verify(costSpanMapper).selectGrouped(TENANT, today.minusDays(29), today, "subAgent", "MODEL");
    }

    @Test
    void toolsAreOrderedByEstimatedContextNotByCost() {
        given("tool",
                tool("small", "2026-12-24", 50, 0, 100, 25, null),
                tool("big", "2026-12-24", 1, 0, 50000, 12500, null));
        when(costSpanMapper.selectEarliestDate(TENANT)).thenReturn(null);
        stubEveryDimension();

        CostAttributionVO vo = costLedgerService.getAttribution(30, 10);

        assertThat(vo.getByTool()).extracting(CostBucketVO::getKey).containsExactly("big", "small");
        assertThat(vo.getTotalCost()).isEqualByComparingTo("0");
        // 没有费用时占比是 0，不是除零；账本还没有明细时 ledgerSince 为空
        assertThat(vo.getByModel()).isEmpty();
        assertThat(vo.getLedgerSince()).isNull();
    }

    @Test
    void limitKeepsTheTopBucketsPerDimension() {
        given("agent", agent(1L, "一", "2026-12-24", "0.030000"),
                agent(2L, "二", "2026-12-24", "0.020000"), agent(3L, "三", "2026-12-24", "0.010000"));
        when(costSpanMapper.selectEarliestDate(TENANT)).thenReturn(null);
        stubEveryDimension();

        CostAttributionVO vo = costLedgerService.getAttribution(30, 2);

        assertThat(vo.getByAgent()).extracting(CostBucketVO::getName).containsExactly("一", "二");
    }

    @Test
    void sameNamedSubAgentsUnderDifferentAgentsStaySeparate() {
        // Summarizer / Planner / Executor-N 这类编排角色各个 Agent 下都有：不能并成一项、只挂第一个 Agent 的名字
        given("subAgent", subAgent(10L, "Summarizer", "甲", "2026-12-24", "0.020000"),
                subAgent(20L, "Summarizer", "乙", "2026-12-24", "0.010000"),
                subAgent(10L, "Summarizer", "甲", "2026-12-23", "0.005000"));
        when(costSpanMapper.selectEarliestDate(TENANT)).thenReturn(null);
        stubEveryDimension();

        CostAttributionVO vo = costLedgerService.getAttribution(30, 10);

        assertThat(vo.getBySubAgent()).hasSize(2);
        assertThat(vo.getBySubAgent()).extracting(CostBucketVO::getKey).containsExactly("10/Summarizer", "20/Summarizer");
        assertThat(vo.getBySubAgent()).extracting(CostBucketVO::getDetail).containsExactly("甲", "乙");
        // 同一个 Agent 下的同名子 Agent跨天合并
        assertThat(vo.getBySubAgent().get(0).getCost()).isEqualByComparingTo("0.0250");
    }

    @Test
    void defaultArgumentsAreThirtyDaysAndTenBuckets() {
        when(costSpanMapper.selectEarliestDate(TENANT)).thenReturn(null);
        stubEveryDimension();

        CostAttributionVO vo = costLedgerService.getAttribution(null, null);

        assertThat(vo.getFromDate()).isEqualTo(today.minusDays(29));
        assertThat(vo.getByAgent()).isEmpty();
        assertThat(vo.getByTool()).isEmpty();
        // 模型维度的分组行只查一次：合计与"按模型"共用
        verify(costSpanMapper, times(1)).selectGrouped(TENANT, today.minusDays(29), today, "model", "MODEL");
        verify(costSpanMapper, times(1)).selectGrouped(TENANT, today.minusDays(29), today, "tool", "TOOL");
    }
}
