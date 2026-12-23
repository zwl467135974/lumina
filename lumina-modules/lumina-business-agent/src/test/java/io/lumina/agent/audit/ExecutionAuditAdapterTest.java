package io.lumina.agent.audit;

import io.lumina.framework.audit.event.AuditEvent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * {@link ExecutionAuditAdapter} 单元测试：运行时审计事件的每个字段都原样进入审计日志
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ExecutionAuditAdapterTest {

    @Test
    void mapsEveryFieldOntoTheAuditEvent() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ExecutionAuditAdapter adapter = new ExecutionAuditAdapter(publisher);

        adapter.publish(new ExecutionAuditEvent("model_route", "EXECUTE", "模型路由：a → b",
                "ModelRoute", "b", 7L, 9L, 42L, "trace-1", "conv-1", ExecutionAuditEvent.METHOD_ENGINE));

        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(publisher).publishEvent(captor.capture());
        AuditEvent event = captor.getValue();
        assertThat(event.getModule()).isEqualTo("model_route");
        assertThat(event.getAction()).isEqualTo("EXECUTE");
        assertThat(event.getDescription()).isEqualTo("模型路由：a → b");
        assertThat(event.getTargetType()).isEqualTo("ModelRoute");
        assertThat(event.getTargetId()).isEqualTo("b");
        assertThat(event.isSuccess()).isTrue();
        assertThat(event.getTenantId()).isEqualTo(7L);
        assertThat(event.getUserId()).isEqualTo(9L);
        assertThat(event.getAgentId()).isEqualTo(42L);
        assertThat(event.getTraceUuid()).isEqualTo("trace-1");
        assertThat(event.getConversationUuid()).isEqualTo("conv-1");
        assertThat(event.getRequestMethod()).isEqualTo("ENGINE");
    }

    @Test
    void descriptionsAreCutToTheAuditColumnLimit() {
        String description = "长".repeat(600);

        ExecutionAuditEvent event = new ExecutionAuditEvent("retrieval", "EXECUTE", description,
                null, null, null, null, null, null, null, null);

        assertThat(event.description()).hasSize(500).endsWith("…");
    }
}
