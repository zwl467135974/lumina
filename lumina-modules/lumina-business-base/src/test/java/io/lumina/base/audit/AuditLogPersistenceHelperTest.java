package io.lumina.base.audit;

import io.lumina.base.infrastructure.entity.AuditLogDO;
import io.lumina.base.infrastructure.mapper.AuditLogMapper;
import io.lumina.base.infrastructure.mapper.UserMapper;
import io.lumina.framework.audit.event.AuditEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AuditLogPersistenceHelper 单元测试
 *
 * <p>操作人姓名补齐：只在事件没带用户名但带了 user_id 时发生；补齐失败不影响审计落库。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class AuditLogPersistenceHelperTest {

    @Mock
    private AuditLogMapper auditLogMapper;

    @Mock
    private UserMapper userMapper;

    @Mock
    private BiFunction<Long, Long, String> resolver;

    private AuditUsernameResolver usernameResolver;

    @BeforeEach
    void setUp() {
        usernameResolver = new AuditUsernameResolver(userMapper);
    }

    @Test
    void resolverFillsInTheNameForEventsThatOnlyCarryAUserId() {
        AuditEvent event = runtimeEvent(5L, 9L, null);

        AuditLogPersistenceHelper.persist(event, auditLogMapper, resolver);
        verify(resolver).apply(5L, 9L);
    }

    @Test
    void aNameOnTheEventWinsAndNoLookupHappens() {
        AuditLogPersistenceHelper.persist(runtimeEvent(5L, 9L, "admin"), auditLogMapper, resolver);

        verify(resolver, never()).apply(anyLong(), anyLong());
        assertThat(saved().getUsername()).isEqualTo("admin");
    }

    @Test
    void noUserIdMeansNoLookupAndNoName() {
        AuditLogPersistenceHelper.persist(runtimeEvent(null, 9L, null), auditLogMapper, resolver);

        verifyNoResolverCall();
        assertThat(saved().getUsername()).isNull();
    }

    @Test
    void aFailingResolverDoesNotLoseTheAuditRow() {
        when(resolver.apply(anyLong(), any())).thenThrow(new IllegalStateException("directory down"));

        AuditLogPersistenceHelper.persist(runtimeEvent(5L, 9L, null), auditLogMapper, resolver);

        AuditLogDO saved = saved();
        assertThat(saved.getUsername()).isNull();
        assertThat(saved.getUserId()).isEqualTo(5L);
        assertThat(saved.getModule()).isEqualTo("model_route");
    }

    @Test
    void legacyOverloadWorksWithoutAResolver() {
        AuditLogPersistenceHelper.persist(runtimeEvent(5L, 9L, null), auditLogMapper);

        assertThat(saved().getUserId()).isEqualTo(5L);
        assertThat(saved().getUsername()).isNull();
    }

    // --- AuditUsernameResolver ---

    @Test
    void resolverLooksTheUserUpAndChecksTheTenant() {
        when(userMapper.selectByUserId(5L)).thenReturn(user(5L, 9L, "alice"));

        assertThat(usernameResolver.resolve(5L, 9L)).isEqualTo("alice");
        assertThat(usernameResolver.resolve(5L, null)).isEqualTo("alice");
        assertThat(usernameResolver.resolve(5L, 8L)).as("user of another tenant is not disclosed").isNull();
    }

    @Test
    void resolverReturnsNullForMissingUsersNullIdsAndLookupFailures() {
        assertThat(usernameResolver.resolve(null, 9L)).isNull();
        verify(userMapper, never()).selectByUserId(anyLong());

        when(userMapper.selectByUserId(5L)).thenReturn(null);
        assertThat(usernameResolver.resolve(5L, 9L)).isNull();

        when(userMapper.selectByUserId(6L)).thenThrow(new IllegalStateException("db down"));
        assertThat(usernameResolver.resolve(6L, 9L)).isNull();
    }

    private void verifyNoResolverCall() {
        verify(resolver, never()).apply(any(), any());
    }

    private AuditLogDO saved() {
        ArgumentCaptor<AuditLogDO> captor = ArgumentCaptor.forClass(AuditLogDO.class);
        verify(auditLogMapper).insert(captor.capture());
        return captor.getValue();
    }

    private static AuditEvent runtimeEvent(Long userId, Long tenantId, String username) {
        return AuditEvent.builder()
                .module("model_route").action("EXECUTE").description("模型路由：a → b")
                .success(true).durationMs(0L).tenantId(tenantId).userId(userId).username(username)
                .agentId(1L).traceUuid("trace-1").requestMethod("ENGINE")
                .build();
    }

    private static io.lumina.base.infrastructure.entity.UserDO user(Long id, Long tenantId, String username) {
        io.lumina.base.infrastructure.entity.UserDO user = new io.lumina.base.infrastructure.entity.UserDO();
        user.setUserId(id);
        user.setTenantId(tenantId);
        user.setUsername(username);
        return user;
    }
}
