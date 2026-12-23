package io.lumina.agent.audit;

/**
 * 运行时审计事件出口
 *
 * <p>业务层实现：把 {@link ExecutionAuditEvent} 转成审计日志发布。实现必须自己吞掉异常——
 * 审计失败不能影响 Agent 执行。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface ExecutionAuditPort {

    /**
     * 发布一条运行时审计事件
     *
     * @param event 已填好归属的事件
     */
    void publish(ExecutionAuditEvent event);
}
