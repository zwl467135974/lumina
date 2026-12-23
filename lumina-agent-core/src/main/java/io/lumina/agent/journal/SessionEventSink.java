package io.lumina.agent.journal;

import java.util.List;

/**
 * 会话事件日志的落盘出口（业务层实现）
 *
 * <p>契约：{@link #append} 返回即表示这批事件已持久化。工具调用意图依赖这一点做写前日志——
 * 意图先于执行落盘，进程崩溃后才能判断"哪些调用可能已经执行、结果未知"。
 * 实现抛异常即视为未持久化，调用方（工具调用处）按未记日志处理：不执行这次工具调用。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface SessionEventSink {

    /**
     * 开启一个 Run，分配它在 Turn 内的序号
     *
     * @param info Run 的归属（runNo 尚未分配）
     * @return 分配到的 runNo（Turn 的首个 Run 为 1）
     */
    int openRun(SessionRunInfo info);

    /**
     * 追加一批事件（同一 Run 内按 seq 升序）
     *
     * @param info    Run 的归属（runNo 已分配）
     * @param events  事件（非空）
     * @throws RuntimeException 持久化失败
     */
    void append(SessionRunInfo info, List<SessionEventRecord> events);
}
