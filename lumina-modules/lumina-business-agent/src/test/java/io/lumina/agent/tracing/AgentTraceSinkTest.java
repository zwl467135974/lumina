package io.lumina.agent.tracing;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.api.vo.AgentTraceVO;
import io.lumina.agent.infrastructure.entity.AgentTraceDO;
import io.lumina.agent.infrastructure.mapper.AgentTraceMapper;
import io.lumina.agent.service.AgentInstanceRegistry;
import io.lumina.agent.tracing.TraceStep;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.LoginContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AgentTraceSink 单元测试
 *
 * <p>落库在异步线程上执行（BaseContext 为空）：租户与发起人必须取启动线程捕获在 TraceContext 上的值。
 * 此前直接读 BaseContext，多租户下所有 Trace 的 tenant_id 都落成 0、create_by 为 null。
 *
 * <p>一次执行落库多次：开始执行插入"执行中"，之后按 trace_uuid 更新（v3.15.0）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class AgentTraceSinkTest {

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    @Test
    void tenantAndCreatorComeFromTheCapturedContextNotTheAsyncThread() {
        AgentTraceMapper mapper = Mockito.mock(AgentTraceMapper.class);
        AgentTraceSink sink = new AgentTraceSink(mapper, new ObjectMapper());
        TraceContext ctx = new TraceContext();
        ctx.setAgentName("internal_llm:llm-judge");
        ctx.setAgentType("INTERNAL_LLM");
        ctx.setAgentId(42L);
        ctx.setTenantId(7L);
        ctx.setCreateBy(5L);
        ctx.setInputText("in");
        ctx.markSuccess("out");
        // 模拟异步落库线程：BaseContext 为空
        BaseContext.clear();

        sink.save(ctx);

        ArgumentCaptor<AgentTraceDO> saved = ArgumentCaptor.forClass(AgentTraceDO.class);
        verify(mapper).insert(saved.capture());
        AgentTraceDO row = saved.getValue();
        assertThat(row.getTenantId()).isEqualTo(7L);
        assertThat(row.getCreateBy()).isEqualTo(5L);
        assertThat(row.getAgentName()).isEqualTo("internal_llm:llm-judge");
        assertThat(row.getAgentType()).isEqualTo("INTERNAL_LLM");
        assertThat(row.getAgentId()).isEqualTo(42L);
        assertThat(row.getStatus()).isEqualTo("SUCCESS");
        assertThat(row.getOutputText()).isEqualTo("out");
    }

    @Test
    void fallsBackToBaseContextWhenTheContextCarriesNoAttribution() {
        AgentTraceMapper mapper = Mockito.mock(AgentTraceMapper.class);
        AgentTraceSink sink = new AgentTraceSink(mapper, new ObjectMapper());
        BaseContext.setCurrent(new LoginContext(3L, 9L, "bob", new String[0], new String[0]));
        TraceContext ctx = new TraceContext();
        ctx.setAgentName("assistant");
        ctx.markSuccess("out");

        sink.save(ctx);

        ArgumentCaptor<AgentTraceDO> saved = ArgumentCaptor.forClass(AgentTraceDO.class);
        verify(mapper).insert(saved.capture());
        assertThat(saved.getValue().getTenantId()).isEqualTo(3L);
        assertThat(saved.getValue().getCreateBy()).isEqualTo(9L);
    }

    @Test
    void missingTenantDefaultsToZero() {
        AgentTraceMapper mapper = Mockito.mock(AgentTraceMapper.class);
        AgentTraceSink sink = new AgentTraceSink(mapper, new ObjectMapper());
        BaseContext.clear();
        TraceContext ctx = new TraceContext();
        ctx.setAgentName("assistant");
        ctx.markSuccess("out");

        sink.save(ctx);

        ArgumentCaptor<AgentTraceDO> saved = ArgumentCaptor.forClass(AgentTraceDO.class);
        verify(mapper).insert(saved.capture());
        assertThat(saved.getValue().getTenantId()).isEqualTo(0L);
        assertThat(saved.getValue().getCreateBy()).isNull();
        // 没有实例注册表：行上不带实例标识
        assertThat(saved.getValue().getInstanceId()).isNull();
    }

    @Test
    void theRunningRowIsUpdatedOnceItExists() {
        AgentTraceMapper mapper = Mockito.mock(AgentTraceMapper.class);
        when(mapper.updateByTraceUuid(any(AgentTraceDO.class))).thenReturn(1);
        AgentTraceSink sink = new AgentTraceSink(mapper, new ObjectMapper());
        TraceContext ctx = new TraceContext();
        ctx.setAgentName("assistant");
        ctx.markSuccess("完成");

        sink.save(ctx);

        // 开始执行时已经插入过：这一笔只更新，不会再插一行（trace_uuid 唯一键）
        ArgumentCaptor<AgentTraceDO> updated = ArgumentCaptor.forClass(AgentTraceDO.class);
        verify(mapper).updateByTraceUuid(updated.capture());
        assertThat(updated.getValue().getTraceUuid()).isEqualTo(ctx.getTraceUuid());
        assertThat(updated.getValue().getStatus()).isEqualTo("SUCCESS");
        verify(mapper, never()).insert(any(AgentTraceDO.class));
    }

    @Test
    void duplicateKeyOnInsertFallsBackToUpdate() {
        AgentTraceMapper mapper = Mockito.mock(AgentTraceMapper.class);
        when(mapper.updateByTraceUuid(any(AgentTraceDO.class))).thenReturn(0);
        Mockito.doThrow(new DuplicateKeyException("Duplicate entry for key 'trace_uuid'"))
                .when(mapper).insert(any(AgentTraceDO.class));
        AgentTraceSink sink = new AgentTraceSink(mapper, new ObjectMapper());
        TraceContext ctx = new TraceContext();
        ctx.setAgentName("assistant");
        ctx.markSuccess("完成");

        assertThatCode(() -> sink.save(ctx)).doesNotThrowAnyException();

        // 更新没命中 → 插入撞唯一键（开始执行时那一笔刚落）→ 再按更新写一次
        verify(mapper, times(2)).updateByTraceUuid(any(AgentTraceDO.class));
    }

    @Test
    void runningRowCarriesTheInstanceIdAndTheStepsSoFar() {
        AgentTraceMapper mapper = Mockito.mock(AgentTraceMapper.class);
        AgentTraceSink sink = new AgentTraceSink(mapper, new ObjectMapper());
        AgentInstanceRegistry registry = Mockito.mock(AgentInstanceRegistry.class);
        when(registry.selfId()).thenReturn("inst-000000000001");
        ReflectionTestUtils.setField(sink, "instanceRegistry", registry);
        TraceContext ctx = new TraceContext();
        ctx.setAgentName("assistant");
        ctx.setInputText("帮我查一下");
        TraceStep step = ctx.newStep("TOOL_CALL", "工具: search");
        step.setInput("{\"q\":1}");
        step.setOutput("命中 2 条");
        step.finish();
        ctx.addStep(step);

        sink.save(ctx);

        ArgumentCaptor<AgentTraceDO> saved = ArgumentCaptor.forClass(AgentTraceDO.class);
        verify(mapper).insert(saved.capture());
        AgentTraceDO row = saved.getValue();
        assertThat(row.getStatus()).isEqualTo(TraceContext.STATUS_RUNNING);
        assertThat(row.getInstanceId()).isEqualTo("inst-000000000001");
        assertThat(row.getFinishedAt()).isNull();
        assertThat(row.getSteps()).contains("工具: search").contains("命中 2 条");
    }

    @Test
    void anInterruptedTraceIsPersistedWithItsStatus() {
        AgentTraceMapper mapper = Mockito.mock(AgentTraceMapper.class);
        AgentTraceSink sink = new AgentTraceSink(mapper, new ObjectMapper());
        TraceContext ctx = new TraceContext();
        ctx.setAgentName("assistant");
        ctx.markInterrupted("执行未正常结束，结果未知");

        sink.save(ctx);

        ArgumentCaptor<AgentTraceDO> saved = ArgumentCaptor.forClass(AgentTraceDO.class);
        verify(mapper).insert(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo("INTERRUPTED");
        assertThat(saved.getValue().getOutputText()).contains("结果未知");
        assertThat(saved.getValue().getFinishedAt()).isNotNull();
        assertThat(saved.getValue().getDurationMs()).isNotNull();
    }

    @Test
    void aFailingWriteIsSwallowedSoTheExecutionIsUnaffected() {
        AgentTraceMapper mapper = Mockito.mock(AgentTraceMapper.class);
        when(mapper.updateByTraceUuid(any(AgentTraceDO.class))).thenThrow(new RuntimeException("数据库不可用"));
        AgentTraceSink sink = new AgentTraceSink(mapper, new ObjectMapper());
        TraceContext ctx = new TraceContext();
        ctx.setAgentName("assistant");
        ctx.markSuccess("完成");

        assertThatCode(() -> sink.save(ctx)).doesNotThrowAnyException();

        verify(mapper, never()).insert(any(AgentTraceDO.class));
    }

    @Test
    void voComputesElapsedDurationForARunningRowOnly() {
        LocalDateTime startedTenSecondsAgo = LocalDateTime.now().minusSeconds(10);
        AgentTraceDO running = new AgentTraceDO();
        running.setStatus("RUNNING");
        running.setStartedAt(startedTenSecondsAgo);
        AgentTraceDO finished = new AgentTraceDO();
        finished.setStatus("SUCCESS");
        finished.setStartedAt(startedTenSecondsAgo);
        finished.setDurationMs(4321L);

        // 执行中的那一行 duration_ms 还是空：耗时按"到现在"算；终态行用落库的耗时
        assertThat(AgentTraceVO.from(running).getDurationMs()).isBetween(9_000L, 60_000L);
        assertThat(AgentTraceVO.from(finished).getDurationMs()).isEqualTo(4321L);
    }
}
