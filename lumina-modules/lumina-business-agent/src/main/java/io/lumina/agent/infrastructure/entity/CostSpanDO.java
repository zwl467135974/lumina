package io.lumina.agent.infrastructure.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 成本账本明细 DO（append-only：步骤发生时写入一次，不做更新；到期由清理任务删除）
 *
 * <p>一行 = 一次模型调用或一次工具调用。费用在写入时按当时的价格算好并留下单价快照——之后改价不改历史。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@TableName("lumina_cost_span")
public class CostSpanDO {

    /** 发起者类型：主 Agent */
    public static final String CALLER_MAIN = "MAIN";
    /** 发起者类型：编排里的子 Agent */
    public static final String CALLER_SUB_AGENT = "SUB_AGENT";
    /** 发起者类型：内部 LLM 调用 */
    public static final String CALLER_INTERNAL_LLM = "INTERNAL_LLM";
    /** 发起者类型：升级前异步任务的回填行 */
    public static final String CALLER_TASK_BACKFILL = "TASK_BACKFILL";

    /** 计价来源：按（协议 + 模型）精确匹配到定价 */
    public static final String PRICING_MATCHED = "MATCHED";
    /** 计价来源：没配这个模型，用 default 兜底行 */
    public static final String PRICING_DEFAULT = "DEFAULT";
    /** 计价来源：连 default 行也没有，用内置价 */
    public static final String PRICING_FALLBACK = "FALLBACK";
    /** 计价来源：不适用（工具调用没有直接费用） */
    public static final String PRICING_NOT_APPLICABLE = "NOT_APPLICABLE";

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属执行的 Trace UUID（回填行是任务 UUID） */
    private String traceUuid;

    /** 执行内的步骤序号（回填行为 0） */
    private Integer seq;

    /** MODEL / TOOL */
    private String spanType;

    /** 发起者类型（见上方 CALLER_* 常量） */
    private String callerType;

    /** 发起者名称（子 Agent 名 / 内部调用的 Agent 名；主 Agent 与回填行为空） */
    private String callerName;

    /** 工具名（仅 TOOL） */
    private String toolName;

    private Long agentId;

    private String agentName;

    private String conversationUuid;

    private String taskUuid;

    /** 模型协议 / 提供者类型 */
    private String provider;

    private String modelName;

    private Integer inputTokens;

    private Integer cachedTokens;

    private Integer outputTokens;

    /** 工具入参字符数（截断前） */
    private Integer inputChars;

    /** 工具结果字符数（截断前） */
    private Integer resultChars;

    /** 工具结果占用上下文的估算 token（不进成本） */
    private Integer estTokens;

    /** 1 成功 / 0 失败 */
    private Integer success;

    private Long durationMs;

    private BigDecimal inputPrice;

    private BigDecimal cachedPrice;

    private BigDecimal outputPrice;

    /** 本次费用（元） */
    private BigDecimal cost;

    /** 计价来源（见上方 PRICING_* 常量） */
    private String pricingSource;

    /** 发生日期（按天汇总用） */
    private LocalDate costDate;

    private Long tenantId;

    private Long userId;

    private LocalDateTime createTime;
}
