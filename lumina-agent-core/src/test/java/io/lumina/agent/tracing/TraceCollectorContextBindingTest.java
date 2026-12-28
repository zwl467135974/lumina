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
        io.lumina.common.core.BaseContext.clear();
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

    // ==================== 启动线程上的绑定 ====================

    @Test
    void detachingAStreamTraceReleasesTheStartingThreadButKeepsTheTraceUuidThere() {
        // 流式装配完成：Trace 只走 Reactor Context，启动线程不再持有它；traceUuid 留到收尾（同线程阻塞订阅时工具 / 审计靠它关联）
        TraceContext streamed = new TraceContext();
        collector.setCurrentContext(streamed);
        io.lumina.common.core.BaseContext.setTraceUuid(streamed.getTraceUuid());

        collector.detachFromThread(streamed);

        assertThat(collector.getCurrentContext()).isNull();
        assertThat(io.lumina.common.core.BaseContext.getTraceUuid()).isEqualTo(streamed.getTraceUuid());
    }

    @Test
    void detachingOnlyUnbindsTheTraceItIsGiven() {
        TraceContext other = new TraceContext();
        collector.setCurrentContext(other);

        collector.detachFromThread(new TraceContext());

        assertThat(collector.getCurrentContext()).isSameAs(other);
    }

    @Test
    void finishingOnAnotherThreadDoesNotTouchThatThreadsOwnBinding() {
        // 流式的收尾跑在 Reactor 的信号线程上：那个线程上要是正绑着别的执行，不能被清掉
        TraceContext streamed = new TraceContext();
        TraceContext other = new TraceContext();
        collector.setCurrentContext(other);
        io.lumina.common.core.BaseContext.setTraceUuid(other.getTraceUuid());

        collector.finishTrace(streamed);

        assertThat(collector.getCurrentContext()).isSameAs(other);
        assertThat(io.lumina.common.core.BaseContext.getTraceUuid()).isEqualTo(other.getTraceUuid());
        assertThat(streamed.getStatus()).isEqualTo(TraceContext.STATUS_INTERRUPTED); // 收尾本身照常：没标终态的按中断闭合
    }

    @Test
    void finishingOnTheStartingThreadClearsItsOwnBinding() {
        TraceContext sync = collector.startTrace("tester");

        collector.finishTrace(sync);

        assertThat(collector.getCurrentContext()).isNull();
        assertThat(io.lumina.common.core.BaseContext.getTraceUuid()).isNull();
    }
}
