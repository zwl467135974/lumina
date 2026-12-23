package io.lumina.agent.policy;

/**
 * 策略求值时的执行上下文（D6）：归属与追踪，写审计与扣留台账用
 *
 * @param agentId          Agent ID
 * @param conversationUuid 会话 UUID（可空）
 * @param userId           发起人（可空：取自 BaseContext）
 * @param traceUuid        执行 Trace（可空：取自 BaseContext）
 * @author Lumina Team
 * @since 3.15.0
 */
public record PolicyContext(Long agentId, String conversationUuid, Long userId, String traceUuid) {

    public static PolicyContext of(Long agentId, String conversationUuid) {
        return new PolicyContext(agentId, conversationUuid, null, null);
    }
}
