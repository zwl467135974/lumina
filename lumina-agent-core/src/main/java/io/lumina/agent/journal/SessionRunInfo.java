package io.lumina.agent.journal;

/**
 * 一个 Run 的归属（每次落盘随事件一起带出，不依赖写入线程上的 ThreadLocal）
 *
 * <p>术语与上游 AgentScope Durable 对齐：Turn = 一个持久的逻辑任务（异步任务 = taskUuid；
 * 交互式执行 = 自己的 Trace UUID），Run = 推进这个 Turn 的一次原生调用（= 一次 Trace）。
 * 续跑不产生新的 Turn，只在同一个 Turn 下开新的 Run（runNo 递增）。
 *
 * @param turnId           Turn ID
 * @param runId            Run ID（= 本次执行的 Trace UUID）
 * @param runNo            Run 在 Turn 内的序号（首次 1，续跑递增；由 Sink 的 openRun 分配）
 * @param tenantId         租户 ID
 * @param userId           发起人用户 ID
 * @param agentId          Agent ID
 * @param agentName        Agent 名称
 * @param agentType        Agent 类型（续跑只对单 Agent 的 ReAct 类开放）
 * @param conversationUuid 会话 UUID（可空）
 * @param taskUuid         异步任务 UUID（非任务入口为空）
 * @param resumedFromRunId 续跑时：从哪次 Run 续（非续跑为空）
 * @param resumedBy        续跑时：发起续跑的用户 ID
 * @author Lumina Team
 * @since 3.15.0
 */
public record SessionRunInfo(String turnId, String runId, int runNo,
                             Long tenantId, Long userId, Long agentId, String agentName, String agentType,
                             String conversationUuid, String taskUuid,
                             String resumedFromRunId, Long resumedBy) {

    /** 非续跑（首次执行）的 Run */
    public SessionRunInfo(String turnId, String runId, int runNo,
                          Long tenantId, Long userId, Long agentId, String agentName, String agentType,
                          String conversationUuid, String taskUuid) {
        this(turnId, runId, runNo, tenantId, userId, agentId, agentName, agentType, conversationUuid, taskUuid, null, null);
    }

    public SessionRunInfo withRunNo(int newRunNo) {
        return new SessionRunInfo(turnId, runId, newRunNo, tenantId, userId, agentId, agentName, agentType,
                conversationUuid, taskUuid, resumedFromRunId, resumedBy);
    }
}
