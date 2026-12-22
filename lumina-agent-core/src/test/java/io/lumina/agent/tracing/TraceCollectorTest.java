package io.lumina.agent.tracing;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.LoginContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TraceCollector 单元测试
 *
 * <p>固定住两点：Trace 的租户 / 发起人在启动线程捕获进 ctx（异步落库线程上没有 BaseContext）；
 * 独立 Trace（内部 LLM 调用）用 saveStandalone 落库，不得覆盖或清掉调用线程上正在进行的执行 Trace。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class TraceCollectorTest {

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    @Test
    void startTraceCapturesTenantAndUserFromTheCallingThread() {
        BaseContext.setCurrent(new LoginContext(7L, 5L, "alice", new String[]{"TENANT_USER"}, new String[0]));
        TraceCollector collector = new TraceCollector(new ObjectMapper());

        TraceContext ctx = collector.startTrace("assistant");

        assertThat(ctx.getTenantId()).isEqualTo(7L);
        assertThat(ctx.getCreateBy()).isEqualTo(5L);
        assertThat(collector.getCurrentContext()).isSameAs(ctx);
        collector.clearCurrentContext();
    }

    @Test
    void saveStandalonePersistsWithoutTouchingTheCurrentTrace() throws Exception {
        TraceCollector collector = new TraceCollector(new ObjectMapper());
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<TraceContext> saved = new AtomicReference<>();
        TraceSink sink = ctx -> {
            saved.set(ctx);
            latch.countDown();
        };
        ReflectionTestUtils.setField(collector, "traceSink", sink);

        BaseContext.setCurrent(new LoginContext(3L, 9L, "bob", new String[0], new String[0]));
        TraceContext running = collector.startTrace("assistant");

        TraceContext standalone = new TraceContext();
        standalone.setAgentName("internal_llm:context-summarizer");
        standalone.setAgentType("INTERNAL_LLM");
        standalone.setTenantId(3L);
        standalone.markSuccess("ok");
        collector.saveStandalone(standalone);

        assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(saved.get()).isSameAs(standalone);
        // 调用线程上正在进行的执行 Trace 不受影响（没有被替换，也没有被清掉）
        assertThat(collector.getCurrentContext()).isSameAs(running);
        collector.finishTrace(running);
        assertThat(collector.getCurrentContext()).isNull();
    }
}
