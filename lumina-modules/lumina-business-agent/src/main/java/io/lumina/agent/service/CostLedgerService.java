package io.lumina.agent.service;

import io.lumina.agent.api.vo.CostAttributionVO;
import io.lumina.agent.api.vo.CostSpanVO;

import java.util.List;

/**
 * 成本账本的读取与维护（归因视图、单次执行的明细、到期清理）
 *
 * <p>计价与汇总视图在 {@link CostService}；这里只读账本、不做计价。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface CostLedgerService {

    /**
     * 成本归因：一段时间内按 Agent / 会话 / 子 Agent / 工具 / 模型 / 执行者类型各花了多少
     *
     * @param days  最近 N 天（今天在内；为空按 30）
     * @param limit 每个维度取前 N（按费用从高到低；工具按估算占用的上下文从大到小）；为空按 10
     * @return 归因结果
     */
    CostAttributionVO getAttribution(Integer days, Integer limit);

    /**
     * 某次执行的账本明细（按步骤序号；推理链页的步骤成本从这里来）
     *
     * @param traceUuid 执行的 Trace UUID
     * @return 明细；这次执行没有可计价的调用时为空列表
     */
    List<CostSpanVO> listSpans(String traceUuid);

    /**
     * 清理超过保留期的账本明细（分批删除避免大事务）
     *
     * @param retentionDays 保留天数
     * @return 删除的行数
     */
    int cleanupExpired(int retentionDays);
}
