package io.lumina.agent.service;

import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.cache.RedisCacheManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * IdempotencyGuard 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class IdempotencyGuardTest {

    @Mock
    private RedisCacheManager redisCacheManager;

    @InjectMocks
    private IdempotencyGuard guard;

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    @Test
    void requestsWithoutAKeyAreNotGuarded() {
        // 不传 Idempotency-Key 的调用方（脚本、旧客户端）不受影响
        assertThatCode(() -> guard.acquireOrThrow("agent:execute", null)).doesNotThrowAnyException();
        assertThatCode(() -> guard.acquireOrThrow("agent:execute", "   ")).doesNotThrowAnyException();

        verifyNoInteractions(redisCacheManager);
    }

    @Test
    void theFirstRequestTakesTheKeyAtomicallyForTheWindow() {
        BaseContext.setTenantId(5L);
        BaseContext.setUserId(10L);
        when(redisCacheManager.setIfAbsent(anyString(), any(), any(Duration.class))).thenReturn(true);

        guard.acquireOrThrow("agent:execute", " req-1 ");

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(redisCacheManager).setIfAbsent(key.capture(), eq("1"), eq(Duration.ofMinutes(30)));
        assertThat(key.getValue()).isEqualTo("idempotent:request:agent:execute:5:10:req-1");
    }

    @Test
    void aRepeatedRequestIsRejectedAsDuplicate() {
        BaseContext.setTenantId(5L);
        BaseContext.setUserId(10L);
        when(redisCacheManager.setIfAbsent(anyString(), any(), any(Duration.class))).thenReturn(false);

        assertThatThrownBy(() -> guard.acquireOrThrow("agent:execute", "req-1"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.DUPLICATE_REQUEST);
    }

    @Test
    void theSameKeyIsScopedByOperationTenantAndUser() {
        BaseContext.setTenantId(5L);
        BaseContext.setUserId(10L);
        assertThat(IdempotencyGuard.cacheKey("agent:execute", "k")).isEqualTo("idempotent:request:agent:execute:5:10:k");

        BaseContext.setUserId(11L);
        assertThat(IdempotencyGuard.cacheKey("agent:execute", "k")).isEqualTo("idempotent:request:agent:execute:5:11:k");

        BaseContext.setUserId(10L);
        assertThat(IdempotencyGuard.cacheKey("agent:chat", "k")).isEqualTo("idempotent:request:agent:chat:5:10:k");

        BaseContext.setTenantId(6L);
        assertThat(IdempotencyGuard.cacheKey("agent:execute", "k")).isEqualTo("idempotent:request:agent:execute:6:10:k");
    }

    @Test
    void missingIdentityContextFallsBackToZero() {
        assertThat(IdempotencyGuard.cacheKey("agent:execute", "k")).isEqualTo("idempotent:request:agent:execute:0:0:k");
    }

    @Test
    void overlongKeysAreRejectedWithoutTouchingRedis() {
        String tooLong = "x".repeat(IdempotencyGuard.MAX_KEY_LENGTH + 1);

        assertThatThrownBy(() -> guard.acquireOrThrow("agent:execute", tooLong))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        verify(redisCacheManager, never()).setIfAbsent(anyString(), any(), any());
    }

    @Test
    void aStoreFailurePropagatesInsteadOfLettingTheExecutionThrough() {
        when(redisCacheManager.setIfAbsent(anyString(), any(), any(Duration.class)))
                .thenThrow(new IllegalStateException("redis down"));

        assertThatThrownBy(() -> guard.acquireOrThrow("agent:execute", "req-1"))
                .isInstanceOf(IllegalStateException.class);
    }
}
