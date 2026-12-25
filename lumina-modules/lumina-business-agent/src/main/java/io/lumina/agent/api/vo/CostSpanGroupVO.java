package io.lumina.agent.api.vo;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 成本账本的分组聚合行（Mapper 直接映射；跨天、跨计价来源的合并与派生指标在 Service 里算）
 *
 * <p>一次查询只按一个维度分组（维度列见各字段，未参与分组的字段为空），外加发生日期与计价来源。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class CostSpanGroupVO {

    /** 发生日期 */
    private LocalDate costDate;

    /** 维度：执行者类型（MAIN / SUB_AGENT / INTERNAL_LLM / TASK_BACKFILL） */
    private String callerType;

    /** 维度：归属 Agent */
    private Long agentId;

    /** 维度：归属 Agent 名称 */
    private String agentName;

    /** 维度：会话 UUID */
    private String conversationUuid;

    /** 维度：子 Agent 名称 */
    private String callerName;

    /** 维度：工具名 */
    private String toolName;

    /** 维度：模型协议 / 提供者 */
    private String provider;

    /** 维度：模型名称 */
    private String modelName;

    /** 计价来源（MATCHED / DEFAULT / FALLBACK / NOT_APPLICABLE） */
    private String pricingSource;

    private Long calls;

    private Long inputTokens;

    private Long cachedTokens;

    private Long outputTokens;

    private Long successCalls;

    private Long durationMs;

    private Long inputChars;

    private Long resultChars;

    private Long estTokens;

    private BigDecimal cost;

    private LocalDateTime lastActiveAt;
}
