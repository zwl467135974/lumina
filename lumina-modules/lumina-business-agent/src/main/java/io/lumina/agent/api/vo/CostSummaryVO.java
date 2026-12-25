package io.lumina.agent.api.vo;

import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 租户消费汇总（读成本账本：模型调用 + 工具调用，不分执行方式与成败）
 *
 * @author Lumina Team
 * @since 2.0.0
 */
@Data
public class CostSummaryVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 起始日期（含）；不传天数时为 null（全部） */
    private LocalDate fromDate;

    /** 结束日期（含）；不传天数时为 null（全部） */
    private LocalDate toDate;

    private String currency;

    /** 有账本明细的执行数 */
    private Long traceCount;

    /** 模型调用次数 */
    private Long modelCalls;

    /** 工具调用次数 */
    private Long toolCalls;

    private Long totalPromptTokens;

    /** 其中缓存命中的输入 token */
    private Long cachedTokens;

    private Long totalCompletionTokens;

    private Long totalTokens;

    /** 模型调用费用合计（元） */
    private BigDecimal totalCost;

    /** 用内置价计价的调用数（这些模型没有配置定价） */
    private Long fallbackPricedCalls;

    /** 用 default 兜底价计价的调用数（这些模型没有按"协议 + 模型"配定价） */
    private Long defaultPricedCalls;

    /** 费用最高的 Agent（取前 10） */
    private List<AgentCostVO> topAgents;

    /**
     * Agent 的费用与用量
     */
    @Data
    public static class AgentCostVO implements Serializable {

        private static final long serialVersionUID = 1L;

        private Long agentId;

        private String agentName;

        private Long tokens;

        private BigDecimal cost;
    }
}
