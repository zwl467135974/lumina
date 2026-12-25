package io.lumina.agent.service;

import io.lumina.agent.api.vo.CostSummaryVO;
import io.lumina.agent.api.vo.CostTrendPointVO;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 成本计算服务
 *
 * <p>v3.15 起成本读**成本账本**（{@code lumina_cost_span}）：每一次模型调用在发生时按当时的价格计价并留下快照，
 * 汇总、趋势、预算、归因都读同一份账本——口径只有这一个。本服务只负责计价（查价、算钱）与汇总视图。
 *
 * @author Lumina Team
 * @since 2.0.0
 */
public interface CostService {

    /**
     * 计价结果：单价快照 + 来源
     *
     * @param provider     模型协议 / 提供者
     * @param modelName    模型名称
     * @param inputPrice   输入单价（元 / 千 token）
     * @param cachedPrice  缓存命中单价（元 / 千 token）；模型没单独配缓存价时等于输入价
     * @param outputPrice  输出单价（元 / 千 token）
     * @param source       计价来源：MATCHED 按模型定价 / DEFAULT 兜底行 / FALLBACK 内置价
     */
    record Quote(String provider, String modelName, BigDecimal inputPrice, BigDecimal cachedPrice,
                 BigDecimal outputPrice, String source) {
    }

    /**
     * 计算一次执行费用（没有缓存命中）
     *
     * @param provider         模型提供商
     * @param modelName        模型名称
     * @param promptTokens     输入 token 数
     * @param completionTokens 输出 token 数
     * @return 费用（元）
     */
    BigDecimal calculateCost(String provider, String modelName, int promptTokens, int completionTokens);

    /**
     * 查价：按（协议 + 模型）精确匹配 → default 兜底行 → 内置价
     *
     * @param provider  模型协议 / 提供者；为空按 default
     * @param modelName 模型名称；为空按 default
     * @return 单价快照与来源
     */
    Quote quote(String provider, String modelName);

    /**
     * 按单价快照计算费用
     *
     * <p>输入 token 含缓存命中的部分：未命中的按输入价、命中的按缓存价、输出按输出价。各保留 6 位小数后相加。
     *
     * @param quote        单价快照
     * @param inputTokens  输入 token（含缓存命中）
     * @param cachedTokens 其中缓存命中的输入 token（超过输入 token 时按输入 token 计）
     * @param outputTokens 输出 token
     * @return 费用（元，6 位小数）
     */
    BigDecimal calculateCost(Quote quote, int inputTokens, int cachedTokens, int outputTokens);

    /**
     * 查询租户消费汇总（读成本账本）
     *
     * @param days 最近 N 天（今天在内）；为空或不大于 0 表示全部
     * @return 汇总数据
     */
    CostSummaryVO getTenantCostSummary(Integer days);

    /**
     * 查询租户每日消费趋势（读成本账本）
     *
     * @param days 查询天数（最近 N 天，今天在内；最大 365）
     * @return 每日一个点（没有消耗的日子也是 0）
     */
    List<CostTrendPointVO> getCostTrend(int days);

    /**
     * 一段时间内、某个预算范围内的已发生费用（预算检查用，读成本账本的计价快照）
     *
     * @param tenantId         租户
     * @param fromDate         起始日期（含）
     * @param agentId          Agent 范围；为空不限
     * @param userId           发起人范围；为空不限
     * @param conversationUuid 会话范围；为空不限
     * @return 费用（元，4 位小数）
     */
    BigDecimal sumLedgerCost(Long tenantId, LocalDate fromDate, Long agentId, Long userId, String conversationUuid);
}
