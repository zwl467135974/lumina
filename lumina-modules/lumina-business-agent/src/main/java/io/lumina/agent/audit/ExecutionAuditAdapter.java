package io.lumina.agent.audit;

import io.lumina.framework.audit.event.AuditEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 运行时审计事件出口：把 agent-core 的 {@link ExecutionAuditEvent} 转成审计日志发布
 *
 * <p>与 MCP 服务端、入站通道的直接发布同一通道（Spring 事件 → auditExecutor 异步落库）。
 * 运行时事件与既有的直接发布点保持一致，不经过审计切面。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Component
@RequiredArgsConstructor
public class ExecutionAuditAdapter implements ExecutionAuditPort {

    private final ApplicationEventPublisher eventPublisher;

    @Override
    public void publish(ExecutionAuditEvent event) {
        eventPublisher.publishEvent(AuditEvent.builder()
                .module(event.module())
                .action(event.action())
                .description(event.description())
                .targetType(event.targetType())
                .targetId(event.targetId())
                .success(true)
                .durationMs(0L)
                .tenantId(event.tenantId())
                .userId(event.userId())
                .agentId(event.agentId())
                .traceUuid(event.traceUuid())
                .conversationUuid(event.conversationUuid())
                .requestMethod(event.requestMethod())
                .build());
    }
}
