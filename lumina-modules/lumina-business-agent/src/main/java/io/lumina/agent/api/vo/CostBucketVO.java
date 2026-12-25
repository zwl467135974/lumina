package io.lumina.agent.api.vo;

import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 成本归因的一个分组（按 Agent / 会话 / 子 Agent / 工具 / 模型 / 执行者类型共用）
 *
 * <p>工具维度没有直接费用（{@code cost} / {@code percent} 为 null），给的是调用次数、成败、耗时与
 * 入参 / 结果的字符数、结果占用上下文的估算 token——估算值不进成本。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class CostBucketVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 分组键：Agent ID / 会话 UUID / 子 Agent 名 / 工具名 / 执行者类型 / "协议/模型"；没有归属会话的执行归到空串 */
    private String key;

    /** 显示名称 */
    private String name;

    /** 补充说明：子 Agent 所属的 Agent、模型所属的协议；没有为 null */
    private String detail;

    /** 调用次数 */
    private Long calls;

    private Long inputTokens;

    /** 其中缓存命中的输入 token */
    private Long cachedTokens;

    private Long outputTokens;

    /** 费用（元）；工具维度为 null */
    private BigDecimal cost;

    /** 占模型调用费用的比例（0-100，两位小数）；工具维度为 null */
    private BigDecimal percent;

    /** 失败次数 */
    private Long failures;

    /** 累计耗时（毫秒） */
    private Long durationMs;

    /** 入参累计字符数（仅工具维度） */
    private Long inputChars;

    /** 结果累计字符数（仅工具维度） */
    private Long resultChars;

    /** 结果占用上下文的估算 token（仅工具维度；估算值，不进成本） */
    private Long estTokens;

    /** 最近一次发生时间 */
    private LocalDateTime lastActiveAt;
}
