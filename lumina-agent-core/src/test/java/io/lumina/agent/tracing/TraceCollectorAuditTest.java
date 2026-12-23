package io.lumina.agent.tracing;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.audit.ExecutionAuditEvent;
import io.lumina.agent.audit.ExecutionAuditPort;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.LoginContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * TraceCollector 的运行时审计事件（模型路由、检索证据）与 Trace UUID 传播
 *
 * <p>固定住四件事：Trace UUID 随 BaseContext 跨线程传播（start 设置、finish 清除）；
 * 模型路由与检索证据经 {@link ExecutionAuditPort} 外抛且带全归属；线程切换后拿不到 TraceContext
 * 时审计归属回退 BaseContext（检索证据不因为线程切换漏记）；审计失败不影响执行。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class TraceCollectorAuditTest {

    private TraceCollector collector;

    private ExecutionAuditPort auditPort;

    @BeforeEach
    void setUp() {
        collector = new TraceCollector(new ObjectMapper());
        auditPort = mock(ExecutionAuditPort.class);
        ReflectionTestUtils.setField(collector, "executionAuditPort", auditPort);
        BaseContext.setCurrent(new LoginContext(7L, 9L, "alice", new String[0], new String[0]));
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private TraceContext runningTrace() {
        TraceContext ctx = collector.startTrace("assistant");
        ctx.setAgentId(42L);
        ctx.setAgentName("assistant");
        ctx.setConversationUuid("conv-1");
        return ctx;
    }

    @Test
    void traceUuidIsPublishedToBaseContextOnStartAndClearedOnFinish() {
        TraceContext ctx = runningTrace();

        assertThat(BaseContext.getTraceUuid()).isEqualTo(ctx.getTraceUuid());

        collector.finishTrace(ctx);

        assertThat(BaseContext.getTraceUuid()).isNull();
    }

    @Test
    void modelRouteIsAuditedWithTheRoutedModelAndFullAttribution() {
        TraceContext ctx = runningTrace();

        collector.auditModelRoute(ctx, "model-a", "model-b");

        ArgumentCaptor<ExecutionAuditEvent> captor = ArgumentCaptor.forClass(ExecutionAuditEvent.class);
        verify(auditPort).publish(captor.capture());
        ExecutionAuditEvent event = captor.getValue();
        assertThat(event.module()).isEqualTo("model_route");
        assertThat(event.action()).isEqualTo("EXECUTE");
        assertThat(event.description()).isEqualTo("模型路由：model-a → model-b");
        assertThat(event.targetId()).isEqualTo("model-b");
        assertThat(event.tenantId()).isEqualTo(7L);
        assertThat(event.userId()).isEqualTo(9L);
        assertThat(event.agentId()).isEqualTo(42L);
        assertThat(event.traceUuid()).isEqualTo(ctx.getTraceUuid());
        assertThat(event.conversationUuid()).isEqualTo("conv-1");
        assertThat(event.requestMethod()).isEqualTo(ExecutionAuditEvent.METHOD_ENGINE);
    }

    @Test
    void defaultModelRouteIsAuditedAsSuch() {
        collector.auditModelRoute(runningTrace(), "model-a", null);

        ArgumentCaptor<ExecutionAuditEvent> captor = ArgumentCaptor.forClass(ExecutionAuditEvent.class);
        verify(auditPort).publish(captor.capture());
        assertThat(captor.getValue().description()).isEqualTo("模型路由：按默认模型 model-a");
        assertThat(captor.getValue().targetId()).isEqualTo("model-a");
    }

    @Test
    void retrievalEvidenceRecordsTheTraceStepAndAuditsOnlyTheEvidenceList() {
        TraceContext ctx = runningTrace();

        collector.recordRetrievalEvidence(ctx, "查询季度毛利率", List.of("doc-1", "doc-2"), 2, 0.87);

        assertThat(ctx.getSteps()).hasSize(1);
        assertThat(ctx.getSteps().get(0).getType()).isEqualTo("RETRIEVAL");
        ArgumentCaptor<ExecutionAuditEvent> captor = ArgumentCaptor.forClass(ExecutionAuditEvent.class);
        verify(auditPort).publish(captor.capture());
        ExecutionAuditEvent event = captor.getValue();
        assertThat(event.module()).isEqualTo("retrieval");
        // 证据 = 文档 ID 清单；检索原文与片段内容不进审计
        assertThat(event.description()).isEqualTo("知识库检索：召回 2 个片段，最高分 0.87；证据：doc-1, doc-2");
        assertThat(event.description()).doesNotContain("查询季度毛利率");
        assertThat(event.targetId()).isEqualTo("conv-1");
        assertThat(event.traceUuid()).isEqualTo(ctx.getTraceUuid());
    }

    @Test
    void retrievalEvidenceFallsBackToBaseContextWhenTheTraceContextIsMissing() {
        TraceContext ctx = runningTrace();
        BaseContext.setAgentId(42L);
        BaseContext.setConversationId("conv-1");
        // 模拟线程切换后 ThreadLocal 取不到 TraceContext：ctx 对象还在，但当前线程上查不到
        collector.clearCurrentContext();

        // 只传 ThreadLocal 的重载
        collector.recordRetrievalEvidence("查询", List.of("doc-9"), 1, 0.5);

        ArgumentCaptor<ExecutionAuditEvent> captor = ArgumentCaptor.forClass(ExecutionAuditEvent.class);
        verify(auditPort).publish(captor.capture());
        ExecutionAuditEvent event = captor.getValue();
        assertThat(event.tenantId()).isEqualTo(7L);
        assertThat(event.userId()).isEqualTo(9L);
        assertThat(event.agentId()).isEqualTo(42L);
        assertThat(event.traceUuid()).isEqualTo(ctx.getTraceUuid());
        assertThat(event.conversationUuid()).isEqualTo("conv-1");
        // 没有 TraceContext 就没有 Trace 步骤可写，但审计事件照发
        assertThat(ctx.getSteps()).isEmpty();
        BaseContext.clearAgentId();
        BaseContext.clearConversationId();
    }

    @Test
    void longEvidenceListsAreTruncatedToTheAuditColumnLimit() {
        List<String> docIds = new java.util.ArrayList<>();
        for (int i = 0; i < 80; i++) {
            docIds.add("knowledge-doc-" + i);
        }

        collector.recordRetrievalEvidence(runningTrace(), "q", docIds, docIds.size(), 0.5);

        ArgumentCaptor<ExecutionAuditEvent> captor = ArgumentCaptor.forClass(ExecutionAuditEvent.class);
        verify(auditPort).publish(captor.capture());
        assertThat(captor.getValue().description().length()).isLessThanOrEqualTo(ExecutionAuditEvent.DESCRIPTION_MAX);
        assertThat(captor.getValue().description()).endsWith("…");
    }

    @Test
    void auditFailureNeverBreaksTheCaller() {
        doThrow(new IllegalStateException("audit down")).when(auditPort).publish(any());
        TraceContext ctx = runningTrace();

        assertThatCode(() -> collector.auditModelRoute(ctx, "a", "b")).doesNotThrowAnyException();
        assertThatCode(() -> collector.recordRetrievalEvidence(ctx, "q", List.of("d"), 1, 0.5))
                .doesNotThrowAnyException();
        assertThat(ctx.getSteps()).hasSize(1);
    }

    @Test
    void withoutThePortNothingIsAuditedButTheTraceStepIsStillRecorded() {
        ReflectionTestUtils.setField(collector, "executionAuditPort", null);
        TraceContext ctx = runningTrace();

        collector.auditModelRoute(ctx, "a", "b");
        collector.recordRetrievalEvidence(ctx, "q", List.of("d"), 1, 0.5);

        verify(auditPort, org.mockito.Mockito.never()).publish(any());
        assertThat(ctx.getSteps()).hasSize(1);
    }

    @Test
    void toolUsageRecordsCarryTraceAndConversation() {
        ToolUsageSink sink = mock(ToolUsageSink.class);
        ReflectionTestUtils.setField(collector, "toolUsageSink", sink);
        TraceContext ctx = runningTrace();

        collector.recordToolUsage(ctx, "search", true, 12, 10, 100);

        ArgumentCaptor<ToolUsageRecord> captor = ArgumentCaptor.forClass(ToolUsageRecord.class);
        verify(sink, org.mockito.Mockito.timeout(2000).times(1)).record(captor.capture());
        assertThat(captor.getValue().getTraceUuid()).isEqualTo(ctx.getTraceUuid());
        assertThat(captor.getValue().getConversationUuid()).isEqualTo("conv-1");
    }
}
