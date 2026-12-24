package io.lumina.agent.tracing;

/**
 * Trace 落库接口
 *
 * <p>agent-core 定义接口，business-agent 实现持久化。
 * 解耦引擎层和数据访问层。
 *
 * @author Lumina Team
 * @since 3.7.0
 */
public interface TraceSink {

    /**
     * 落库：按 {@code traceUuid} 插入或更新
     *
     * <p>一次执行会调用多次：开始时（状态 RUNNING，没有步骤）、执行中（按步骤刷新进度）、
     * 结束时（终态）。每次都读 ctx 的当前状态，同一 Trace 的多次调用由调用方保证按序执行。
     *
     * @param ctx Trace 上下文
     */
    void save(TraceContext ctx);
}
