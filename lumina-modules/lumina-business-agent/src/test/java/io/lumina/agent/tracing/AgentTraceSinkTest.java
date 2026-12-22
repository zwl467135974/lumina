package io.lumina.agent.tracing;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.infrastructure.entity.AgentTraceDO;
import io.lumina.agent.infrastructure.mapper.AgentTraceMapper;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.LoginContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

/**
 * AgentTraceSink 单元测试
 *
 * <p>落库在异步线程上执行（BaseContext 为空）：租户与发起人必须取启动线程捕获在 TraceContext 上的值。
 * 此前直接读 BaseContext，多租户下所有 Trace 的 tenant_id 都落成 0、create_by 为 null。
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
    }
}
