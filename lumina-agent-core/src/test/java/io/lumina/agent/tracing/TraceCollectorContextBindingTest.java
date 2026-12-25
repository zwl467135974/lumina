package io.lumina.agent.tracing;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link TraceCollector#withCurrentContext}：把一次执行的 Trace 绑到执行它的线程上（流式路径里同步执行的段落）
 *
 * <p>编排器用 agent.call().block() 另起 Reactor 链，Tracer 兜底读线程上的 Trace——绑定要准时出现、用完还原，
 * 不能把上一次执行的 Trace 留在工作线程上。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class TraceCollectorContextBindingTest {

    private final TraceCollector collector = new TraceCollector(new ObjectMapper());

    @AfterEach
    void tearDown() {
        collector.clearCurrentContext();
    }

    @Test
    void bindsTheTraceWhileTheActionRunsAndClearsItAfterwards() {
        TraceContext trace = new TraceContext();

        TraceContext seen = TraceCollector.withCurrentContext(trace, collector::getCurrentContext);

        assertThat(seen).isSameAs(trace);
        assertThat(collector.getCurrentContext()).isNull();
    }

    @Test
    void restoresTheTraceThatWasOnTheThreadBefore() {
        TraceContext outer = new TraceContext();
        collector.setCurrentContext(outer);

        TraceContext seen = TraceCollector.withCurrentContext(new TraceContext(), collector::getCurrentContext);

        assertThat(seen).isNotSameAs(outer);
        assertThat(collector.getCurrentContext()).isSameAs(outer);
    }

    @Test
    void clearsTheBindingWhenTheActionThrows() {
        assertThatThrownBy(() -> TraceCollector.withCurrentContext(new TraceContext(), () -> {
            throw new IllegalStateException("编排失败");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(collector.getCurrentContext()).isNull();
    }

    @Test
    void noTraceLeavesTheThreadAlone() {
        TraceContext existing = new TraceContext();
        collector.setCurrentContext(existing);

        String result = TraceCollector.withCurrentContext(null, () -> "done");

        assertThat(result).isEqualTo("done");
        assertThat(collector.getCurrentContext()).isSameAs(existing);
    }
}
