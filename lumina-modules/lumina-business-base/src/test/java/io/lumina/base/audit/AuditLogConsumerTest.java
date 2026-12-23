package io.lumina.base.audit;

import io.lumina.base.infrastructure.mapper.AuditLogMapper;
import io.lumina.framework.audit.event.AuditEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/**
 * AuditLogConsumer 单元测试
 *
 * <p>验证 MQ 消费者正确将 AuditEvent 持久化为 AuditLogDO。
 *
 * @author Lumina Team
 * @since 3.3.1
 */
@ExtendWith(MockitoExtension.class)
class AuditLogConsumerTest {

    @Mock
    private AuditLogMapper auditLogMapper;

    @Mock
    private AuditUsernameResolver usernameResolver;

    @InjectMocks
    private AuditLogConsumer consumer;

    @Test
    void onMessagePersistsAuditLog() {
        AuditEvent event = AuditEvent.builder()
                .module("agent")
                .action("CREATE")
                .description("创建 Agent")
                .targetType("AgentController")
                .targetId("42")
                .success(true)
                .durationMs(150L)
                .tenantId(100L)
                .userId(200L)
                .username("admin")
                .requestMethod("POST")
                .requestUrl("/api/v1/agents")
                .requestIp("192.168.1.1")
                .build();

        consumer.onMessage(event);

        ArgumentCaptor<io.lumina.base.infrastructure.entity.AuditLogDO> captor =
                ArgumentCaptor.forClass(io.lumina.base.infrastructure.entity.AuditLogDO.class);
        verify(auditLogMapper).insert(captor.capture());

        io.lumina.base.infrastructure.entity.AuditLogDO saved = captor.getValue();
        assertThat(saved.getModule()).isEqualTo("agent");
        assertThat(saved.getAction()).isEqualTo("CREATE");
        assertThat(saved.getTargetId()).isEqualTo("42");
        assertThat(saved.getStatus()).isEqualTo(1); // success
        assertThat(saved.getDurationMs()).isEqualTo(150L);
        assertThat(saved.getTenantId()).isEqualTo(100L);
        assertThat(saved.getUserId()).isEqualTo(200L);
        assertThat(saved.getUsername()).isEqualTo("admin");
    }

    @Test
    void failedEventRecordsStatusZero() {
        AuditEvent event = AuditEvent.builder()
                .module("user")
                .action("DELETE")
                .success(false)
                .errorMsg("权限不足")
                .durationMs(50L)
                .tenantId(1L)
                .build();

        consumer.onMessage(event);

        ArgumentCaptor<io.lumina.base.infrastructure.entity.AuditLogDO> captor =
                ArgumentCaptor.forClass(io.lumina.base.infrastructure.entity.AuditLogDO.class);
        verify(auditLogMapper).insert(captor.capture());

        assertThat(captor.getValue().getStatus()).isEqualTo(0); // failure
        assertThat(captor.getValue().getErrorMsg()).isEqualTo("权限不足");
    }

    @Test
    void runtimeEventWithoutUsernameGetsTheOperatorNameResolved() {
        // 引擎在工作线程上发布的事件只带 user_id：按 (userId, tenantId) 补齐姓名快照
        AuditEvent event = AuditEvent.builder()
                .module("model_route")
                .action("EXECUTE")
                .description("模型路由：a → b")
                .success(true)
                .durationMs(0L)
                .tenantId(7L)
                .userId(200L)
                .agentId(1L)
                .traceUuid("trace-1")
                .requestMethod("ENGINE")
                .build();
        when(usernameResolver.resolve(200L, 7L)).thenReturn("alice");

        consumer.onMessage(event);

        ArgumentCaptor<io.lumina.base.infrastructure.entity.AuditLogDO> captor =
                ArgumentCaptor.forClass(io.lumina.base.infrastructure.entity.AuditLogDO.class);
        verify(auditLogMapper).insert(captor.capture());
        assertThat(captor.getValue().getUsername()).isEqualTo("alice");
        assertThat(captor.getValue().getUserId()).isEqualTo(200L);
        assertThat(captor.getValue().getTraceUuid()).isEqualTo("trace-1");
    }

    @Test
    void eventCarryingItsOwnUsernameNeverTriggersALookup() {
        AuditEvent event = AuditEvent.builder()
                .module("agent").action("EXECUTE").success(true).tenantId(1L).userId(1L).username("admin").build();

        consumer.onMessage(event);

        verifyNoInteractions(usernameResolver);
    }

    @Test
    void persistenceFailureDoesNotPropagate() {
        AuditEvent event = AuditEvent.builder()
                .module("test")
                .action("TEST")
                .success(true)
                .build();

        doThrow(new RuntimeException("DB connection lost"))
                .when(auditLogMapper).insert(any(io.lumina.base.infrastructure.entity.AuditLogDO.class));

        // 持久化失败不应传播异常（Helper 内部 catch）
        org.assertj.core.api.Assertions.assertThatCode(() -> consumer.onMessage(event))
                .doesNotThrowAnyException();

        verify(auditLogMapper).insert(any(io.lumina.base.infrastructure.entity.AuditLogDO.class));
    }
}
