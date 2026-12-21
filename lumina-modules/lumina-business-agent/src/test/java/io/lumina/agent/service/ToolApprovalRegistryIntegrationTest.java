package io.lumina.agent.service;

import io.lumina.agent.BaseIntegrationTest;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.domain.enums.ToolApprovalStatusEnum;
import io.lumina.agent.domain.model.ToolApprovalRecord;
import io.lumina.agent.service.impl.NotificationToolApprovalPort;
import io.lumina.agent.service.impl.ToolApprovalServiceImpl;
import io.lumina.agent.tool.security.ToolExecutionContext;
import io.lumina.common.core.BaseContext;
import io.lumina.framework.cache.RedisCacheManager;
import io.lumina.notification.event.NotificationEventPublisher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 工具审批登记表集成测试（真实 Redis）：记录往返、决定权抢占、跨实例决定
 *
 * <p>第二个"实例"用同一个 {@link RedisCacheManager} 另建一个 {@link ToolApprovalRegistry} 模拟——
 * 各实例共用 Redis，区别只在进程内的等待方。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ToolApprovalRegistryIntegrationTest extends BaseIntegrationTest {

    private static final Long TENANT = 9301L;

    private static final Long REQUESTER = 93011L;

    private static final Long APPROVER = 93099L;

    private static final Duration TTL = Duration.ofMinutes(5);

    @Autowired
    private RedisCacheManager redisCacheManager;

    @Autowired
    private ToolApprovalRegistry registry;

    @AfterEach
    void tearDown() {
        BaseContext.clear();
        redisCacheManager.deleteByPattern("lumina:tool:approval:*");
    }

    private ToolApprovalRecord pending(String approvalId) {
        ToolApprovalRecord record = new ToolApprovalRecord();
        record.setApprovalId(approvalId);
        record.setTenantId(TENANT);
        record.setRequesterUserId(REQUESTER);
        record.setConversationId("conv-1");
        record.setToolName("util.httpRequest");
        record.setCategory("util.http");
        record.setReason("高危");
        record.setParamsPreview("{\"url\":\"https://x\",\"token\":\"******\"}");
        record.setStatus(ToolApprovalStatusEnum.PENDING.name());
        record.setCreatedAt(System.currentTimeMillis());
        record.setExpiresAt(System.currentTimeMillis() + 60000L);
        return record;
    }

    @Test
    void recordRoundTripsThroughRedis() {
        String approvalId = UUID.randomUUID().toString();
        Object before = redisCacheManager.get("lumina:tool:approval:" + approvalId);
        assertThat(before).isNull();

        assertThat(registry.create(pending(approvalId), TTL)).isTrue();

        ToolApprovalRecord loaded = registry.find(approvalId);
        assertThat(loaded).isNotNull();
        assertThat(loaded.isPending()).isTrue();
        assertThat(loaded.getTenantId()).isEqualTo(TENANT);
        assertThat(loaded.getRequesterUserId()).isEqualTo(REQUESTER);
        assertThat(loaded.getToolName()).isEqualTo("util.httpRequest");
        assertThat(loaded.getParamsPreview()).isEqualTo("{\"url\":\"https://x\",\"token\":\"******\"}");
        assertThat(loaded.getExpiresAt() - loaded.getCreatedAt()).isEqualTo(60000L);
    }

    @Test
    void decisionClaimAdmitsOnlyOneWinner() {
        String approvalId = UUID.randomUUID().toString();
        registry.create(pending(approvalId), TTL);
        ToolApprovalRegistry otherInstance = new ToolApprovalRegistry(redisCacheManager);

        assertThat(otherInstance.claim(approvalId, TTL)).isTrue();
        // 另一个人（或另一个实例）同时点：不生效
        assertThat(registry.claim(approvalId, TTL)).isFalse();
        // 同一方重复提交：同样不生效
        assertThat(otherInstance.claim(approvalId, TTL)).isFalse();
    }

    @Test
    void waiterOnSameInstanceIsWokenByDecision() throws Exception {
        String approvalId = UUID.randomUUID().toString();
        CompletableFuture<Boolean> verdict = registry.await(approvalId);
        registry.create(pending(approvalId), TTL);

        assertThat(registry.claim(approvalId, TTL)).isTrue();
        ToolApprovalRecord record = registry.find(approvalId);
        record.settle(ToolApprovalStatusEnum.REJECTED, APPROVER, System.currentTimeMillis());
        assertThat(registry.update(record, TTL)).isTrue();

        assertThat(registry.wake(approvalId, false)).isTrue();
        assertThat(verdict.get(1, TimeUnit.SECONDS)).isFalse();
        // 等待方已清理：再次唤醒无人接收
        assertThat(registry.wake(approvalId, true)).isFalse();
        assertThat(registry.find(approvalId).getStatus()).isEqualTo(ToolApprovalStatusEnum.REJECTED.name());
    }

    @Test
    void approvalDecidedOnAnotherInstanceUnblocksWaitingCall() throws Exception {
        LuminaAgentProperties props = new LuminaAgentProperties();
        props.getTool().getSecurity().setApprovalTimeoutSeconds(10);
        AtomicReference<String> approvalId = new AtomicReference<>();
        // 实例 A：发起调用并在审批端口里等待
        ToolApprovalRegistry instanceA = new ToolApprovalRegistry(redisCacheManager) {
            @Override
            public boolean create(ToolApprovalRecord record, Duration ttl) {
                approvalId.set(record.getApprovalId());
                return super.create(record, ttl);
            }
        };
        // 实例 B：审批人的决定落在另一个实例上
        ToolApprovalRegistry instanceB = new ToolApprovalRegistry(redisCacheManager);
        ToolApprovalService serviceA = new ToolApprovalServiceImpl(instanceA, new LuminaAgentProperties());
        ToolApprovalService serviceB = new ToolApprovalServiceImpl(instanceB, new LuminaAgentProperties());
        NotificationToolApprovalPort portA = new NotificationToolApprovalPort(
                Mockito.mock(NotificationEventPublisher.class), instanceA, serviceA, props, null);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> waiting = executor.submit(() -> portA.requestApproval(new ToolExecutionContext(
                    "util.httpRequest", "util.http", "{\"url\":\"https://x\"}",
                    "conv-1", TENANT, REQUESTER, null), "高危"));
            long deadline = System.currentTimeMillis() + 5000L;
            while (approvalId.get() == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L);
            }
            assertThat(approvalId.get()).as("待审批记录应已登记").isNotNull();

            BaseContext.setTenantId(TENANT);
            BaseContext.setUserId(APPROVER);
            BaseContext.setPermissions(new String[]{ToolApprovalService.APPROVAL_PERMISSION});
            assertThat(serviceB.decide(approvalId.get(), true)).isTrue();

            assertThat(waiting.get(5, TimeUnit.SECONDS)).isTrue();
            // 记录已是终态：第二次点击不生效
            assertThat(serviceB.decide(approvalId.get(), false)).isFalse();
            assertThat(instanceA.find(approvalId.get()).getDecidedBy()).isEqualTo(APPROVER);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void expiredApprovalIsSettledByWaitingSideAndRejectsLaterDecision() {
        String approvalId = UUID.randomUUID().toString();
        ToolApprovalRecord expired = pending(approvalId);
        expired.setExpiresAt(System.currentTimeMillis() - 1000L);
        registry.create(expired, TTL);
        ToolApprovalService service = new ToolApprovalServiceImpl(registry, new LuminaAgentProperties());

        assertThat(service.settleExpired(approvalId)).isTrue();

        BaseContext.setTenantId(TENANT);
        BaseContext.setUserId(REQUESTER);
        assertThat(service.decide(approvalId, true)).isFalse();
        assertThat(registry.find(approvalId).getStatus()).isEqualTo(ToolApprovalStatusEnum.EXPIRED.name());
    }
}
