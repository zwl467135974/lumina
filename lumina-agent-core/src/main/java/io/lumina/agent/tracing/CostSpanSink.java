package io.lumina.agent.tracing;

/**
 * 成本账本出口（业务模块实现，镜像 {@link TraceSink} 模式）
 *
 * <p>账本与推理链步骤同源：一次执行里每一次模型调用、工具调用是一个计费单元（span），
 * 数据来自 {@link TraceContext} 的步骤，不另起采集点。agent-core 不依赖持久层也不做计价；
 * business-agent 提供实现，按步骤计价后写入 lumina_cost_span。
 *
 * <p>调用时机与 {@link TraceSink#save} 完全一致：在 Trace 落库之后、同一条按序执行的链上调用
 * （开始执行时没有步骤、执行中按步骤刷新、收尾时终态）。因此实现只需记住"已经同步到第几步"，
 * 这次没写进去的，下一次同步会补上——收尾那次同步把执行期间的缺口全部补齐。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface CostSpanSink {

    /**
     * 把 ctx 里新增的步骤同步进账本（幂等：同一步骤重复同步不产生重复的行）
     *
     * <p>异步线程中调用，实现需自行容错：异常不应外抛（调用方也只会记录）。
     *
     * @param ctx Trace 上下文（读当前状态，步骤取快照）
     */
    void sync(TraceContext ctx);
}
