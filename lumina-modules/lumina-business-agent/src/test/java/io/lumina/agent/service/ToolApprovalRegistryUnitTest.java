package io.lumina.agent.service;

import io.lumina.agent.domain.enums.ToolApprovalStatusEnum;
import io.lumina.agent.domain.model.ToolApprovalRecord;
import io.lumina.framework.cache.RedisCacheManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 工具审批登记表单元测试：Redis 不可用时 fail-closed + 本实例等待方生命周期
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class ToolApprovalRegistryUnitTest {

    @Mock
    private RedisCacheManager redisCacheManager;

    private ToolApprovalRegistry registry;

    private ToolApprovalRecord record() {
        ToolApprovalRecord record = new ToolApprovalRecord();
        record.setApprovalId("appr-01");
        record.setStatus(ToolApprovalStatusEnum.PENDING.name());
        record.setExpiresAt(System.currentTimeMillis() + 60000L);
        return record;
    }

    // ==================== Redis 不可用 ====================

    @Test
    void redisOutageFailsClosedOnEveryOperation() {
        registry = new ToolApprovalRegistry(redisCacheManager);
        org.mockito.Mockito.doThrow(new IllegalStateException("Redis 不可用"))
                .when(redisCacheManager).set(anyString(), any(), any(Duration.class));
        when(redisCacheManager.get(anyString()))
                .thenThrow(new IllegalStateException("Redis 不可用"));
        when(redisCacheManager.setIfAbsent(anyString(), any(), any(Duration.class)))
                .thenThrow(new IllegalStateException("Redis 不可用"));

        assertThat(registry.create(record(), Duration.ofMinutes(1))).as("登记失败").isFalse();
        assertThat(registry.find("appr-01")).as("读取按不存在处理").isNull();
        assertThat(registry.claim("appr-01", Duration.ofMinutes(1))).as("抢占按已被决定处理").isFalse();
        assertThat(registry.update(record(), Duration.ofMinutes(1))).as("写入失败").isFalse();
    }

    // ==================== 本实例等待方 ====================

    @Test
    void waiterIsWokenOnceThenCleanedUp() throws Exception {
        registry = new ToolApprovalRegistry(redisCacheManager);

        CompletableFuture<Boolean> verdict = registry.await("appr-01");

        assertThat(registry.wake("appr-01", true)).isTrue();
        assertThat(verdict.get(1, TimeUnit.SECONDS)).isTrue();
        assertThat(registry.wake("appr-01", true)).as("等待方完成后自动清理").isFalse();
    }

    @Test
    void discardDropsWaiterWithoutCompletingIt() {
        registry = new ToolApprovalRegistry(redisCacheManager);

        CompletableFuture<Boolean> verdict = registry.await("appr-01");
        registry.discard("appr-01");

        assertThat(verdict.isDone()).isFalse();
        assertThat(registry.wake("appr-01", true)).isFalse();
        verify(redisCacheManager, never()).get(anyString());
    }

    @Test
    void ttlHelpersKeepRecordsBeyondDeadline() {
        // 登记：超时时长 + 60 秒保留
        assertThat(ToolApprovalRegistry.ttlFor(120)).isEqualTo(Duration.ofSeconds(180));
        // 决定时：距截止时间为止 + 60 秒保留
        long now = System.currentTimeMillis();
        assertThat(ToolApprovalRegistry.ttlUntil(now + 30000L, now)).isEqualTo(Duration.ofSeconds(90));
        // 已过截止时间：只保留 60 秒
        assertThat(ToolApprovalRegistry.ttlUntil(now - 5000L, now)).isEqualTo(Duration.ofSeconds(60));
    }
}
