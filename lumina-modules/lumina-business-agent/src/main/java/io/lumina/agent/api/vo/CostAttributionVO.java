package io.lumina.agent.api.vo;

import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 成本归因（一段时间内，按各维度拆开：每个 Agent、每次会话、每个工具与子 Agent 各花了多少）
 *
 * <p>口径与预算、成本汇总、趋势一致：都读成本账本里写入时算好的计价快照。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class CostAttributionVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 起始日期（含） */
    private LocalDate fromDate;

    /** 结束日期（含） */
    private LocalDate toDate;

    private String currency;

    /** 模型调用费用合计（元） */
    private BigDecimal totalCost;

    /** 模型调用次数 */
    private Long modelCalls;

    /** 工具调用次数 */
    private Long toolCalls;

    /** 涉及的执行数 */
    private Long traces;

    private Long inputTokens;

    private Long cachedTokens;

    private Long outputTokens;

    private Long totalTokens;

    /** 用内置价计价的调用数：这些模型既没配定价、也没有 default 兜底行，费用只是粗估——需要在模型定价里补上 */
    private Long fallbackPricedCalls;

    /** 用 default 兜底价计价的调用数：这些模型没有按（协议 + 模型）配定价 */
    private Long defaultPricedCalls;

    /** 账本从哪天开始有数据（之前的消耗不在账本里）；没有数据时为 null */
    private LocalDate ledgerSince;

    /** 按执行者类型：主 Agent / 子 Agent / 内部 LLM 调用 / 升级前任务回填 */
    private List<CostBucketVO> byActorType;

    /** 按 Agent（费用从高到低，取前 N） */
    private List<CostBucketVO> byAgent;

    /** 按会话（费用从高到低，取前 N） */
    private List<CostBucketVO> byConversation;

    /** 按子 Agent（费用从高到低，取前 N） */
    private List<CostBucketVO> bySubAgent;

    /** 按模型（费用从高到低，取前 N） */
    private List<CostBucketVO> byModel;

    /** 按工具（没有直接费用；按估算占用的上下文从大到小，取前 N） */
    private List<CostBucketVO> byTool;
}
