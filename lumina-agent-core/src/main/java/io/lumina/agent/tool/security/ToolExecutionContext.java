package io.lumina.agent.tool.security;

/**
 * 工具执行上下文（安全检查的只读视图）
 *
 * <p>携带工具调用的身份信息，供拦截器/守卫/审批做决策。
 * 借鉴 DeepSeek Harness 的"身份保护"设计：上下文在进入安全管线时物化，
 * 策略只能读身份做判断，不能篡改调用再放行。
 *
 * @author Lumina Team
 * @since 3.11.0
 */
public final class ToolExecutionContext {

    private final String toolName;
    private final String category;
    private final String paramsJson;
    private final String conversationId;
    private final Long tenantId;
    private final Long userId;
    private final Boolean readOnlyHint;
    private final Long agentId;
    private final String traceUuid;

    public ToolExecutionContext(String toolName, String category, String paramsJson,
                                String conversationId, Long tenantId, Long userId) {
        this(toolName, category, paramsJson, conversationId, tenantId, userId, null);
    }

    public ToolExecutionContext(String toolName, String category, String paramsJson,
                                String conversationId, Long tenantId, Long userId,
                                Boolean readOnlyHint) {
        this(toolName, category, paramsJson, conversationId, tenantId, userId, readOnlyHint, null, null);
    }

    public ToolExecutionContext(String toolName, String category, String paramsJson,
                                String conversationId, Long tenantId, Long userId,
                                Boolean readOnlyHint, Long agentId, String traceUuid) {
        this.toolName = toolName;
        this.category = category;
        this.paramsJson = paramsJson;
        this.conversationId = conversationId;
        this.tenantId = tenantId;
        this.userId = userId;
        this.readOnlyHint = readOnlyHint;
        this.agentId = agentId;
        this.traceUuid = traceUuid;
    }

    public String getToolName() {
        return toolName;
    }

    public String getCategory() {
        return category;
    }

    public String getParamsJson() {
        return paramsJson;
    }

    public String getConversationId() {
        return conversationId;
    }

    public Long getTenantId() {
        return tenantId;
    }

    public Long getUserId() {
        return userId;
    }

    /**
     * 工具的只读提示（内置工具的 {@code @AgentTool.readOnly} 或 MCP Tool Annotations，可空 = 未知）
     */
    public Boolean getReadOnlyHint() {
        return readOnlyHint;
    }

    /** 发起调用的 Agent ID（可空） */
    public Long getAgentId() {
        return agentId;
    }

    /** 所属执行 Trace UUID（审批记录、审计事件据此关联到这次执行；可空） */
    public String getTraceUuid() {
        return traceUuid;
    }
}
