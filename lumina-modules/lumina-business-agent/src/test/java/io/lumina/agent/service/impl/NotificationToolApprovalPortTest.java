package io.lumina.agent.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.domain.enums.ToolApprovalStatusEnum;
import io.lumina.agent.domain.model.ToolApprovalRecord;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.agent.service.ConversationStreamBridge;
import io.lumina.agent.service.ToolApprovalRegistry;
import io.lumina.agent.service.ToolApprovalService;
import io.lumina.agent.tool.security.ToolExecutionContext;
import io.lumina.agent.util.JsonUtils;
import io.lumina.notification.event.NotificationEvent;
import io.lumina.notification.event.NotificationEventPublisher;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 通知渠道审批端口单元测试（v3.15.0）：登记、同实例唤醒、跨实例轮询、超时、中断，全部 fail-closed
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class NotificationToolApprovalPortTest {

    private static final Long TENANT = 9301L;

    private static final Long REQUESTER = 93011L;

    private static final Long APPROVER = 93099L;

    @Mock
    private NotificationEventPublisher publisher;

    @Mock
    private ToolApprovalRegistry registry;

    @Mock
    private ToolApprovalService approvalService;

    private LuminaAgentProperties props;

    private NotificationToolApprovalPort port;

    @BeforeEach
    void setUp() {
        props = new LuminaAgentProperties();
        port = new NotificationToolApprovalPort(publisher, registry, approvalService, props, null);
    }

    private ToolExecutionContext ctx(Long userId) {
        return new ToolExecutionContext("util.httpRequest", "util.http",
                "{\"url\":\"https://x\",\"token\":\"secret-value\"}", "conv-1", TENANT, userId, null);
    }

    private ToolApprovalRecord stored(ToolApprovalStatusEnum status) {
        ToolApprovalRecord record = new ToolApprovalRecord();
        record.setApprovalId("stored");
        record.setTenantId(TENANT);
        record.setRequesterUserId(REQUESTER);
        record.setStatus(status.name());
        record.setCreatedAt(System.currentTimeMillis());
        record.setExpiresAt(System.currentTimeMillis() + 60000L);
        return record;
    }

    // ==================== 登记失败与无接收人 ====================

    @Test
    void noReceiverFailsClosedWithoutRegistering() {
        assertThat(port.requestApproval(ctx(null), "高危")).isFalse();

        verifyNoInteractions(registry, publisher, approvalService);
    }

    @Test
    void registryCreateFailureFailsClosedWithoutNotifying() {
        when(registry.await(anyString())).thenReturn(new CompletableFuture<>());
        when(registry.create(any(), any(Duration.class))).thenReturn(false);

        assertThat(port.requestApproval(ctx(REQUESTER), "高危")).isFalse();

        verify(registry).discard(anyString());
        verifyNoInteractions(publisher, approvalService);
    }

    @Test
    void recordCarriesIdentityMaskedPreviewAndDeadline() {
        props.getTool().getSecurity().setApproverUserIds(List.of(APPROVER));
        props.getTool().getSecurity().setApprovalTimeoutSeconds(120);
        CompletableFuture<Boolean> verdict = new CompletableFuture<>();
        verdict.complete(false);
        when(registry.await(anyString())).thenReturn(verdict);
        when(registry.create(any(), any(Duration.class))).thenReturn(true);

        port.requestApproval(ctx(REQUESTER), "高危");

        ArgumentCaptor<ToolApprovalRecord> recordCaptor = ArgumentCaptor.forClass(ToolApprovalRecord.class);
        ArgumentCaptor<Duration> ttlCaptor = ArgumentCaptor.forClass(Duration.class);
        verify(registry).create(recordCaptor.capture(), ttlCaptor.capture());
        ToolApprovalRecord record = recordCaptor.getValue();
        assertThat(record.getApprovalId()).isNotBlank();
        assertThat(record.getTenantId()).isEqualTo(TENANT);
        assertThat(record.getRequesterUserId()).isEqualTo(REQUESTER);
        assertThat(record.getConversationId()).isEqualTo("conv-1");
        assertThat(record.getToolName()).isEqualTo("util.httpRequest");
        assertThat(record.getStatus()).isEqualTo(ToolApprovalStatusEnum.PENDING.name());
        assertThat(record.getReason()).isEqualTo("高危");
        assertThat(record.getParamsPreview()).contains("******").doesNotContain("secret-value");
        assertThat(record.getExpiresAt() - record.getCreatedAt()).isEqualTo(120000L);
        // 存活时间 = 超时时长 + 60 秒保留
        assertThat(ttlCaptor.getValue()).isEqualTo(Duration.ofSeconds(180));

        // 审批人名单非空：审批人收到确认请求，发起人收到一条知会
        ArgumentCaptor<NotificationEvent> eventCaptor = ArgumentCaptor.forClass(NotificationEvent.class);
        verify(publisher, times(2)).publish(eventCaptor.capture());
        NotificationEvent toApprover = eventCaptor.getAllValues().get(0);
        assertThat(toApprover.getUserId()).isEqualTo(APPROVER);
        assertThat(toApprover.getCategory()).isEqualTo("SYSTEM");
        assertThat(toApprover.getTitle()).isEqualTo("工具调用确认：util.httpRequest");
        assertThat(toApprover.getContent())
                .contains("原因：高危", "参数：", "******", "会话：conv-1", "请在 120 秒内确认")
                // 面向用户的文案：不再让人手工调接口，也不回显凭据
                .doesNotContain("POST", "审批 ID", "secret-value");
        assertThat(toApprover.getSeverity()).isEqualTo("WARN");
        assertThat(toApprover.getRefType()).isEqualTo("TOOL_APPROVAL");
        assertThat(toApprover.getRefId()).isEqualTo(record.getApprovalId());
        NotificationEvent toRequester = eventCaptor.getAllValues().get(1);
        assertThat(toRequester.getUserId()).isEqualTo(REQUESTER);
        assertThat(toRequester.getTitle()).isEqualTo("你发起的工具调用等待确认：util.httpRequest");
        assertThat(toRequester.getSeverity()).isEqualTo("INFO");
        assertThat(toRequester.getRefId()).isEqualTo(record.getApprovalId());
    }

    // ==================== 接收人 ====================

    @Test
    void withoutApproversOnlyRequesterIsNotified() {
        CompletableFuture<Boolean> verdict = new CompletableFuture<>();
        verdict.complete(true);
        when(registry.await(anyString())).thenReturn(verdict);
        when(registry.create(any(), any(Duration.class))).thenReturn(true);

        assertThat(port.requestApproval(ctx(REQUESTER), "高危")).isTrue();

        ArgumentCaptor<NotificationEvent> eventCaptor = ArgumentCaptor.forClass(NotificationEvent.class);
        verify(publisher).publish(eventCaptor.capture());
        assertThat(eventCaptor.getValue().getUserId()).isEqualTo(REQUESTER);
        assertThat(eventCaptor.getValue().getTitle()).isEqualTo("工具调用确认：util.httpRequest");
        assertThat(eventCaptor.getValue().getSeverity()).isEqualTo("WARN");
    }

    @Test
    void requesterWhoIsAlsoApproverGetsASingleNotice() {
        props.getTool().getSecurity().setApproverUserIds(List.of(REQUESTER));
        CompletableFuture<Boolean> verdict = new CompletableFuture<>();
        verdict.complete(true);
        when(registry.await(anyString())).thenReturn(verdict);
        when(registry.create(any(), any(Duration.class))).thenReturn(true);

        assertThat(port.requestApproval(ctx(REQUESTER), "高危")).isTrue();

        verify(publisher).publish(any());
    }

    @Test
    void longParameterPreviewIsAbbreviatedInNotice() {
        CompletableFuture<Boolean> verdict = new CompletableFuture<>();
        verdict.complete(false);
        when(registry.await(anyString())).thenReturn(verdict);
        when(registry.create(any(), any(Duration.class))).thenReturn(true);
        ToolExecutionContext longParams = new ToolExecutionContext("util.httpRequest", "util.http",
                "{\"text\":\"" + "a".repeat(1000) + "\"}", "conv-1", TENANT, REQUESTER, null);

        port.requestApproval(longParams, "高危");

        ArgumentCaptor<NotificationEvent> eventCaptor = ArgumentCaptor.forClass(NotificationEvent.class);
        verify(publisher).publish(eventCaptor.capture());
        String content = eventCaptor.getValue().getContent();
        assertThat(content).contains("…").doesNotContain("a".repeat(300));
        assertThat(content.length()).isLessThan(400);
    }

    // ==================== 同实例决定 ====================

    @Test
    void sameInstanceDecisionReturnsWithoutPolling() throws Exception {
        CompletableFuture<Boolean> verdict = new CompletableFuture<>();
        when(registry.await(anyString())).thenReturn(verdict);
        when(registry.create(any(), any(Duration.class))).thenReturn(true);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> outcome = executor.submit(() -> port.requestApproval(ctx(REQUESTER), "高危"));
            Thread.sleep(200L);
            long decidedAt = System.currentTimeMillis();
            verdict.complete(true);

            assertThat(outcome.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(System.currentTimeMillis() - decidedAt)
                    .isLessThan(NotificationToolApprovalPort.POLL_INTERVAL_MS);
        } finally {
            executor.shutdownNow();
        }
        // 决定之后回读一次记录是为了带上决定人（确认卡显示"由谁批准"），不是轮询：只读这一次
        verify(registry, times(1)).find(anyString());
    }

    // ==================== 会话流事件（聊天确认卡） ====================

    @Test
    void approvalEventsAreBridgedIntoTheConversationStreamInOrder() throws Exception {
        ConversationStreamBridge bridge = new ConversationStreamBridge();
        ReflectionTestUtils.setField(port, "conversationStreamBridge", bridge);
        CompletableFuture<Boolean> verdict = new CompletableFuture<>();
        when(registry.await(anyString())).thenReturn(verdict);
        when(registry.create(any(), any(Duration.class))).thenReturn(true);
        ToolApprovalRecord decided = stored(ToolApprovalStatusEnum.APPROVED);
        decided.setDecidedBy(APPROVER);
        when(registry.find(anyString())).thenReturn(decided);

        // 对话流：引擎的流保持打开，直到审批结束
        AtomicReference<FluxSink<StreamChunk>> engine = new AtomicReference<>();
        List<StreamChunk> received = new CopyOnWriteArrayList<>();
        CompletableFuture<Void> streamDone = bridge
                .mergeInto("conv-1", Flux.<StreamChunk>create(engine::set))
                .doOnNext(received::add)
                .then()
                .toFuture();
        awaitCondition(() -> engine.get() != null);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> outcome = executor.submit(() -> port.requestApproval(ctx(REQUESTER), "会修改数据"));
            awaitCondition(() -> received.size() == 1);

            JsonNode required = JsonUtils.OBJECT_MAPPER.readTree(received.get(0).content());
            assertThat(received.get(0).type()).isEqualTo(StreamEventType.TOOL_APPROVAL_REQUIRED);
            assertThat(required.get("toolName").asText()).isEqualTo("util.httpRequest");
            assertThat(required.get("reason").asText()).isEqualTo("会修改数据");
            assertThat(required.get("timeoutSeconds").asLong())
                    .isEqualTo(props.getTool().getSecurity().getApprovalTimeoutSeconds());
            assertThat(required.get("requestedBy").asLong()).isEqualTo(REQUESTER);
            assertThat(required.get("canDecide").asBoolean()).isTrue();
            // 敏感参数在事件里必须是掩码后的
            assertThat(required.get("paramsPreview").asText()).doesNotContain("secret-value");
            String approvalId = required.get("approvalId").asText();
            assertThat(approvalId).isNotBlank();

            verdict.complete(true);
            assertThat(outcome.get(5, TimeUnit.SECONDS)).isTrue();
            awaitCondition(() -> received.size() == 2);

            JsonNode result = JsonUtils.OBJECT_MAPPER.readTree(received.get(1).content());
            assertThat(received.get(1).type()).isEqualTo(StreamEventType.TOOL_APPROVAL_RESULT);
            assertThat(result.get("approvalId").asText()).isEqualTo(approvalId);
            assertThat(result.get("outcome").asText()).isEqualTo("APPROVED");
            assertThat(result.get("decidedBy").asLong()).isEqualTo(APPROVER);
            assertThat(result.get("waitedMs").asLong()).isGreaterThanOrEqualTo(0);
        } finally {
            executor.shutdownNow();
        }

        // 引擎的流结束 → 合并流结束
        engine.get().complete();
        streamDone.get(5, TimeUnit.SECONDS);
        assertThat(received).hasSize(2);
    }

    @Test
    void cardWithholdsDecideButtonsFromRequesterOnceApproversAreConfigured() throws Exception {
        // 职责分离：配置了审批人之后，发起人看到的是"等待审批人处理"，而不是批准按钮
        props.getTool().getSecurity().setApproverUserIds(List.of(APPROVER));
        ConversationStreamBridge bridge = new ConversationStreamBridge();
        ReflectionTestUtils.setField(port, "conversationStreamBridge", bridge);
        CompletableFuture<Boolean> verdict = new CompletableFuture<>();
        when(registry.await(anyString())).thenReturn(verdict);
        when(registry.create(any(), any(Duration.class))).thenReturn(true);
        ToolApprovalRecord decided = stored(ToolApprovalStatusEnum.APPROVED);
        decided.setDecidedBy(APPROVER);
        when(registry.find(anyString())).thenReturn(decided);

        AtomicReference<FluxSink<StreamChunk>> engine = new AtomicReference<>();
        List<StreamChunk> received = new CopyOnWriteArrayList<>();
        bridge.mergeInto("conv-1", Flux.<StreamChunk>create(engine::set)).doOnNext(received::add).subscribe();
        awaitCondition(() -> engine.get() != null);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> outcome = executor.submit(() -> port.requestApproval(ctx(REQUESTER), "会修改数据"));
            awaitCondition(() -> received.size() == 1);

            JsonNode required = JsonUtils.OBJECT_MAPPER.readTree(received.get(0).content());
            assertThat(required.get("canDecide").asBoolean()).isFalse();

            verdict.complete(true);
            assertThat(outcome.get(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            executor.shutdownNow();
            engine.get().complete();
        }
    }

    @Test
    void withoutAConversationNothingIsBridged() {
        ConversationStreamBridge bridge = mock(ConversationStreamBridge.class);
        ReflectionTestUtils.setField(port, "conversationStreamBridge", bridge);
        CompletableFuture<Boolean> verdict = new CompletableFuture<>();
        when(registry.await(anyString())).thenReturn(verdict);
        when(registry.create(any(), any(Duration.class))).thenReturn(true);
        verdict.complete(false);

        ToolExecutionContext noConversation = new ToolExecutionContext("util.httpRequest", "util.http",
                "{}", null, TENANT, REQUESTER, null);

        assertThat(port.requestApproval(noConversation, "高危")).isFalse();

        verifyNoInteractions(bridge);
    }

    @Test
    void noResultEventWhenTheCardNeverReachedTheStream() {
        ConversationStreamBridge bridge = mock(ConversationStreamBridge.class);
        when(bridge.publish(anyString(), any())).thenReturn(false);
        ReflectionTestUtils.setField(port, "conversationStreamBridge", bridge);
        CompletableFuture<Boolean> verdict = new CompletableFuture<>();
        when(registry.await(anyString())).thenReturn(verdict);
        when(registry.create(any(), any(Duration.class))).thenReturn(true);
        verdict.complete(true);

        assertThat(port.requestApproval(ctx(REQUESTER), "高危")).isTrue();

        // 确认卡没发出去，就不能再发一条没有对应卡片的结果
        ArgumentCaptor<StreamChunk> events = ArgumentCaptor.forClass(StreamChunk.class);
        verify(bridge, times(1)).publish(anyString(), events.capture());
        assertThat(events.getValue().type()).isEqualTo(StreamEventType.TOOL_APPROVAL_REQUIRED);
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("等待条件超时");
            }
            Thread.sleep(20L);
        }
    }

    // ==================== 其他实例的决定（轮询） ====================

    @Test
    void decisionMadeOnOtherInstanceIsSeenByPolling() {
        CompletableFuture<Boolean> verdict = new CompletableFuture<>();
        when(registry.await(anyString())).thenReturn(verdict);
        when(registry.create(any(), any(Duration.class))).thenReturn(true);
        when(registry.find(anyString()))
                .thenReturn(stored(ToolApprovalStatusEnum.APPROVED), stored(ToolApprovalStatusEnum.REJECTED));

        long start = System.currentTimeMillis();
        assertThat(port.requestApproval(ctx(REQUESTER), "高危")).isTrue();
        assertThat(System.currentTimeMillis() - start)
                .isGreaterThanOrEqualTo(NotificationToolApprovalPort.POLL_INTERVAL_MS - 200L);

        assertThat(port.requestApproval(ctx(REQUESTER), "高危")).isFalse();
    }

    @Test
    void lostRecordDuringWaitFailsClosed() {
        when(registry.await(anyString())).thenReturn(new CompletableFuture<>());
        when(registry.create(any(), any(Duration.class))).thenReturn(true);
        when(registry.find(anyString())).thenReturn(null);

        assertThat(port.requestApproval(ctx(REQUESTER), "高危")).isFalse();

        verify(approvalService, never()).settleExpired(anyString());
    }

    // ==================== 可观测 ====================

    @Test
    @SuppressWarnings("unchecked")
    void outcomeMetricsCountEveryRequestByResult() {
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        ObjectProvider<MeterRegistry> meterRegistryProvider = mock(ObjectProvider.class);
        when(meterRegistryProvider.getIfAvailable()).thenReturn(meterRegistry);
        NotificationToolApprovalPort metered = new NotificationToolApprovalPort(
                publisher, registry, approvalService, props, meterRegistryProvider);
        when(registry.await(anyString())).thenAnswer(invocation -> new CompletableFuture<>());
        when(registry.create(any(), any(Duration.class))).thenReturn(false, true);
        when(registry.find(anyString())).thenReturn(stored(ToolApprovalStatusEnum.APPROVED));

        metered.requestApproval(ctx(null), "高危");
        metered.requestApproval(ctx(REQUESTER), "高危");
        assertThat(metered.requestApproval(ctx(REQUESTER), "高危")).isTrue();

        String counter = NotificationToolApprovalPort.APPROVAL_COUNTER;
        assertThat(meterRegistry.counter(counter, "name", "util.httpRequest", "outcome",
                NotificationToolApprovalPort.OUTCOME_UNAVAILABLE).count()).isEqualTo(2.0d);
        assertThat(meterRegistry.counter(counter, "name", "util.httpRequest", "outcome",
                NotificationToolApprovalPort.OUTCOME_APPROVED).count()).isEqualTo(1.0d);
        assertThat(meterRegistry.timer(NotificationToolApprovalPort.APPROVAL_WAIT_TIMER,
                "outcome", NotificationToolApprovalPort.OUTCOME_APPROVED).count()).isEqualTo(1L);
        assertThat(meterRegistry.timer(NotificationToolApprovalPort.APPROVAL_WAIT_TIMER,
                "outcome", NotificationToolApprovalPort.OUTCOME_REJECTED).count()).isZero();
    }

    @Test
    void metricsFailureNeverChangesApprovalResult() {
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry() {
            @Override
            public io.micrometer.core.instrument.Counter counter(String name, String... tags) {
                throw new IllegalStateException("指标故障");
            }
        };
        @SuppressWarnings("unchecked")
        ObjectProvider<MeterRegistry> meterRegistryProvider = mock(ObjectProvider.class);
        when(meterRegistryProvider.getIfAvailable()).thenReturn(meterRegistry);
        NotificationToolApprovalPort metered = new NotificationToolApprovalPort(
                publisher, registry, approvalService, props, meterRegistryProvider);
        CompletableFuture<Boolean> verdict = new CompletableFuture<>();
        verdict.complete(true);
        when(registry.await(anyString())).thenReturn(verdict);
        when(registry.create(any(), any(Duration.class))).thenReturn(true);

        assertThat(metered.requestApproval(ctx(REQUESTER), "高危")).isTrue();
    }

    // ==================== 超时与中断 ====================

    @Test
    void timeoutSettlesExpiredAndFailsClosed() {
        props.getTool().getSecurity().setApprovalTimeoutSeconds(1);
        when(registry.await(anyString())).thenReturn(new CompletableFuture<>());
        when(registry.create(any(), any(Duration.class))).thenReturn(true);
        when(registry.find(anyString())).thenReturn(stored(ToolApprovalStatusEnum.PENDING));

        long start = System.currentTimeMillis();
        assertThat(port.requestApproval(ctx(REQUESTER), "高危")).isFalse();
        assertThat(System.currentTimeMillis() - start).isGreaterThanOrEqualTo(900L);

        verify(approvalService).settleExpired(anyString());
        verify(registry).discard(anyString());
    }

    @Test
    void interruptedWaitSettlesExpiredBeforeRestoringInterruptFlag() throws Exception {
        when(registry.await(anyString())).thenReturn(new CompletableFuture<>());
        when(registry.create(any(), any(Duration.class))).thenReturn(true);
        AtomicBoolean interruptedWhileSettling = new AtomicBoolean(true);
        AtomicBoolean interruptFlagRestored = new AtomicBoolean();
        doAnswer(invocation -> {
            interruptedWhileSettling.set(Thread.currentThread().isInterrupted());
            return true;
        }).when(approvalService).settleExpired(anyString());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> outcome = executor.submit(() -> {
                boolean approved = port.requestApproval(ctx(REQUESTER), "高危");
                interruptFlagRestored.set(Thread.currentThread().isInterrupted());
                return approved;
            });
            Thread.sleep(300L);
            executor.shutdownNow();

            assertThat(outcome.get(5, TimeUnit.SECONDS)).isFalse();
        } finally {
            executor.shutdownNow();
        }
        // 结算时中断标志尚未恢复（带中断标志发 Redis 命令会直接失败），结算后恢复
        assertThat(interruptedWhileSettling).isFalse();
        assertThat(interruptFlagRestored).isTrue();
        verify(registry, never()).wake(anyString(), anyBoolean());
    }
}
