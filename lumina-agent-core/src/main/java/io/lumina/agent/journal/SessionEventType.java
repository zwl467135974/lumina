package io.lumina.agent.journal;

/**
 * 会话事件类型（自有词汇表，对齐 AG-UI 事件名 + 运行生命周期）
 *
 * <p>一次执行（Run）内按 seq 顺序出现：
 * {@code RUN_STARTED → [MODEL_INPUT → MODEL_CALL_FINISHED → TOOL_CALL_STARTED → TOOL_CALL_FINISHED|FAILED → CHECKPOINT]* → RUN_FINISHED}
 *
 * <p>续跑（C5）的 Run 以 {@link #RUN_RESUMED} 开头。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class SessionEventType {

    /** Run 开始（seq 恒为 1）：输入、Agent */
    public static final String RUN_STARTED = "RUN_STARTED";

    /** Run 是一次续跑：从哪个 Run 续、哪些工具调用结果未知、怎么处理 */
    public static final String RUN_RESUMED = "RUN_RESUMED";

    /** 一次模型调用的可见输入（相对上一次调用的增量，model_visible=true） */
    public static final String MODEL_INPUT = "MODEL_INPUT";

    /** 一次模型调用结束：token 用量、结束原因、耗时 */
    public static final String MODEL_CALL_FINISHED = "MODEL_CALL_FINISHED";

    /** 工具调用意图（写前日志：先于执行落盘，model_visible=true） */
    public static final String TOOL_CALL_STARTED = "TOOL_CALL_STARTED";

    /** 工具调用成功结束：模型可见的最终结果 */
    public static final String TOOL_CALL_FINISHED = "TOOL_CALL_FINISHED";

    /** 工具调用失败 / 被拒绝 */
    public static final String TOOL_CALL_FAILED = "TOOL_CALL_FAILED";

    /** 安全边界：没有未完成的工具调用，可以从这里续跑 */
    public static final String CHECKPOINT = "CHECKPOINT";

    /** 输出侧策略动作（D6）：脱敏 / 扣留 / 中断，只记规则与位置，不记原文 */
    public static final String POLICY_ACTION = "POLICY_ACTION";

    /** Run 结束：状态、最终回复、token 汇总 */
    public static final String RUN_FINISHED = "RUN_FINISHED";

    private SessionEventType() {}
}
