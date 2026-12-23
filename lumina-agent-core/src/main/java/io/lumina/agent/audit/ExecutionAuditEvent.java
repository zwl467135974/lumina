package io.lumina.agent.audit;

/**
 * 执行链路上的审计事件（运行时 AI 事件）
 *
 * <p>模型路由、检索证据这类事件发生在 agent-core 的执行链路里，agent-core 不依赖审计模块，
 * 所以只定义与存储无关的事件形状，由业务层经 {@link ExecutionAuditPort} 转成审计日志落库。
 * 归属字段（租户 / 发起人 / Agent / Trace / 会话）由发布点从 {@code TraceContext} 填好带出，
 * 不依赖发布线程上的 ThreadLocal。
 *
 * @param module           审计模块（model_route / retrieval）
 * @param action           操作类型
 * @param description      描述（审计表 description 列上限 500 字符）
 * @param targetType       目标类型
 * @param targetId         目标 ID
 * @param tenantId         租户 ID
 * @param userId           发起人用户 ID
 * @param agentId          Agent ID
 * @param traceUuid        所属执行 Trace UUID
 * @param conversationUuid 所属会话 UUID
 * @param requestMethod    请求方式标记（运行时事件统一为 ENGINE）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public record ExecutionAuditEvent(String module, String action, String description,
                                  String targetType, String targetId,
                                  Long tenantId, Long userId, Long agentId,
                                  String traceUuid, String conversationUuid, String requestMethod) {

    /** 运行时事件的请求方式标记 */
    public static final String METHOD_ENGINE = "ENGINE";

    /** 审计表 description 列上限 */
    public static final int DESCRIPTION_MAX = 500;

    /**
     * 构造并截断描述到审计列上限
     */
    public ExecutionAuditEvent {
        if (description != null && description.length() > DESCRIPTION_MAX) {
            description = description.substring(0, DESCRIPTION_MAX - 1) + "…";
        }
    }
}
