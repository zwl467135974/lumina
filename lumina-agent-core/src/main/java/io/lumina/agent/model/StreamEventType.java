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

    /** 推理片段（思考过程） */
    public static final String REASONING_CHUNK = "REASONING_CHUNK";
    public static final String REASONING = "REASONING";
    public static final String POST_REASONING = "POST_REASONING";

    /** 行动片段（工具调用过程） */
    public static final String ACTING_CHUNK = "ACTING_CHUNK";
    public static final String ACTING = "ACTING";
    public static final String POST_ACTING = "POST_ACTING";

    /** 最终结果 */
    public static final String FINAL = "FINAL";
    public static final String AGENT_RESULT = "AGENT_RESULT";

    /** 工具执行结果（过程事件，不进正文；content 为工具输出文本） */
    public static final String TOOL_RESULT = "TOOL_RESULT";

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
