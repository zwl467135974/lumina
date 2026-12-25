package io.lumina.agent.tracing;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

/**
 * 推理链单步记录
 *
 * <p>表示 Agent 执行过程中的一个步骤（推理/工具调用/RAG检索/记忆注入）。
 *
 * <p>v3.15 起步骤带归因：谁发起的（{@code actorType} / {@code actor}）、用的哪个模型
 * （{@code model} / {@code provider} / {@code cachedTokens}）、工具入参与结果的完整字符数。
 * 成本账本（{@link CostSpanSink}）按这些字段归因计价；旧数据没有这些字段，读到的是 null。
 *
 * @author Lumina Team
 * @since 3.7.0
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class TraceStep {

    /** 执行者类型：主 Agent */
    public static final String ACTOR_MAIN = "MAIN";
    /** 执行者类型：编排里的子 Agent（多 Agent 的专家、PlanAndExecute 的规划 / 执行器） */
    public static final String ACTOR_SUB_AGENT = "SUB_AGENT";
    /** 执行者类型：内部 LLM 调用（上下文摘要、复杂度路由、LLM 评分…） */
    public static final String ACTOR_INTERNAL_LLM = "INTERNAL_LLM";

    /** 步骤序号（从 1 开始） */
    private int seq;

    /** 步骤类型：REASONING / TOOL_CALL / RETRIEVAL / MEMORY_INJECTION / SUMMARIZE */
    private String type;

    /** 步骤名称（如"推理 第1轮"/"工具: webSearch"） */
    private String name;

    /** 输入内容（截断到 500 字符） */
    private String input;

    /** 输出内容（截断到 500 字符） */
    private String output;

    /** 输入 Token（仅 REASONING 步骤有值） */
    private Integer promptTokens;

    /** 输出 Token（仅 REASONING 步骤有值） */
    private Integer completionTokens;

    /** 耗时（毫秒） */
    private long durationMs;

    /** 执行者类型（见上方常量）：主 Agent、编排里的子 Agent，还是内部 LLM 调用；归因不到时为空 */
    private String actorType;

    /** 执行者：这一步是哪个 Agent 发起的（主 Agent / 子 Agent / 内部 LLM 调用的 Agent 名）；归因不到时为空 */
    private String actor;

    /** 工具名（仅 TOOL_CALL 步骤有值） */
    private String toolName;

    /** 模型名称（仅 REASONING 步骤有值） */
    private String model;

    /** 模型协议 / 提供者类型，如 openai、dashscope（仅 REASONING 步骤有值；计价用） */
    private String provider;

    /** 缓存命中的输入 Token，包含在 promptTokens 里（仅模型回报了缓存用量的 REASONING 步骤有值） */
    private Integer cachedTokens;

    /** 入参的完整字符数（截断前；仅 TOOL_CALL 步骤有值） */
    private Integer inputChars;

    /** 结果的完整字符数（截断前；仅 TOOL_CALL 步骤有值） */
    private Integer outputChars;

    /** 这一步是否成功：工具调用失败、被守卫拒绝为 false；为空表示成功或不适用 */
    private Boolean success;

    /**
     * 步骤开始时间戳（内部用，不序列化）
     *
     * <p>字段是 transient，但 Lombok 生成了 getter，Jackson 认的是 getter——不加 {@code JsonIgnore}
     * 它会跟着写进 steps JSON（v3.15 补上）。
     */
    @JsonIgnore
    private transient long startTimestamp;

    /**
     * 创建并启动计时
     */
    public static TraceStep start(int seq, String type, String name) {
        TraceStep step = new TraceStep();
        step.setSeq(seq);
        step.setType(type);
        step.setName(name);
        step.startTimestamp = System.currentTimeMillis();
        return step;
    }

    /**
     * 完成计时
     */
    public void finish() {
        this.durationMs = System.currentTimeMillis() - startTimestamp;
    }

    /**
     * 截断文本到指定长度
     */
    public static String truncate(String text, int maxLen) {
        if (text == null) return null;
        return text.length() > maxLen ? text.substring(0, maxLen) + "..." : text;
    }
}
