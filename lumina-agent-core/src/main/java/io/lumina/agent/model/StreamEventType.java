package io.lumina.agent.model;

/**
 * 流式事件类型常量
 *
 * <p>AgentScope 流式执行时下发的事件类型标识，统一管理避免硬编码字符串。
 *
 * @author Lumina Team
 * @since 2.0.0
 */
public final class StreamEventType {

    private StreamEventType() {
    }

    /** 思考增量（模型的 thinking/reasoning 内容；content 为增量文本，不是正文） */
    public static final String REASONING_CHUNK = "REASONING_CHUNK";
    public static final String REASONING = "REASONING";
    public static final String POST_REASONING = "POST_REASONING";

    /**
     * 正文增量（模型输出的可见文本，content 为增量文本）。
     *
     * <p>一段回复的正文先以 {@code TEXT_CHUNK} 逐段下发，结束时再由 {@link #FINAL} 下发完整终态文本；
     * 终态与其前的增量重复，展示方按"增量是否已包含终态"去重。工具调用之前的正文是过程叙述，
     * 不属于最终回答（最终回答以 {@code FINAL} 为准）。
     */
    public static final String TEXT_CHUNK = "TEXT_CHUNK";

    /** 行动片段（工具调用过程） */
    public static final String ACTING_CHUNK = "ACTING_CHUNK";
    public static final String ACTING = "ACTING";
    public static final String POST_ACTING = "POST_ACTING";

    /** 最终结果（一段回复的完整终态文本；带 tokenUsage，last=true 表示该段结束） */
    public static final String FINAL = "FINAL";
    public static final String AGENT_RESULT = "AGENT_RESULT";

    /** 工具调用开始（content 为 JSON：toolCallId、toolCallName） */
    public static final String TOOL_CALL_START = "TOOL_CALL_START";

    /** 工具调用参数增量（content 为 JSON：toolCallId、delta） */
    public static final String TOOL_CALL_ARGS = "TOOL_CALL_ARGS";

    /** 工具调用参数结束（content 为 JSON：toolCallId） */
    public static final String TOOL_CALL_END = "TOOL_CALL_END";

    /** 工具执行结果（过程事件，不进正文；content 为 JSON：toolCallId、toolCallName、content、state） */
    public static final String TOOL_RESULT = "TOOL_RESULT";

    /** 工具执行结果增量（流式工具的中间输出；content 为 JSON：toolCallId、delta） */
    public static final String TOOL_RESULT_CHUNK = "TOOL_RESULT_CHUNK";

    /** RAG 检索来源（含文档名、相似度分数、文本片段） */
    public static final String RAG_SOURCES = "RAG_SOURCES";

    /**
     * 工具调用等待人工确认（content 为 JSON：approvalId、toolName、reason、paramsPreview、expiresAt 等）。
     * 只会出现在带会话的对话流里；没有会话的入口（OpenAI 兼容、A2A）走通知审批
     */
    public static final String TOOL_APPROVAL_REQUIRED = "TOOL_APPROVAL_REQUIRED";

    /** 工具调用审批结果（content 为 JSON：approvalId、toolName、outcome、decidedBy、waitedMs） */
    public static final String TOOL_APPROVAL_RESULT = "TOOL_APPROVAL_RESULT";

    /** 错误 */
    public static final String ERROR = "ERROR";
}
