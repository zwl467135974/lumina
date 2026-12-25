package io.lumina.agent.api.vo;

import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 成本账本的一条明细（一次模型调用或一次工具调用）
 *
 * <p>费用是写入时按当时价格算好的；{@code inputPrice} / {@code cachedPrice} / {@code outputPrice} 是当时的单价快照。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class CostSpanVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 所属执行的 Trace UUID */
    private String traceUuid;

    /** 执行内的步骤序号 */
    private Integer seq;

    /** MODEL / TOOL */
    private String spanType;

    /** 发起者类型：MAIN / SUB_AGENT / INTERNAL_LLM / TASK_BACKFILL */
    private String callerType;

    /** 发起者名称（子 Agent 名 / 内部调用的 Agent 名）；主 Agent 为 null */
    private String callerName;

    /** 工具名（仅 TOOL） */
    private String toolName;

    private Long agentId;

    private String agentName;

    /** 模型协议 / 提供者（仅 MODEL） */
    private String provider;

    /** 模型名称（仅 MODEL） */
    private String modelName;

    private Integer inputTokens;

    private Integer cachedTokens;

    private Integer outputTokens;

    /** 入参字符数（仅 TOOL） */
    private Integer inputChars;

    /** 结果字符数（仅 TOOL） */
    private Integer resultChars;

    /** 结果占用上下文的估算 token（仅 TOOL；估算值，不进成本） */
    private Integer estTokens;

    /** 是否成功 */
    private Boolean success;

    private Long durationMs;

    private BigDecimal inputPrice;

    private BigDecimal cachedPrice;

    private BigDecimal outputPrice;

    /** 本次费用（元）；工具调用为 0 */
    private BigDecimal cost;

    /** 计价来源：MATCHED / DEFAULT / FALLBACK / NOT_APPLICABLE */
    private String pricingSource;

    private LocalDateTime createTime;
}
