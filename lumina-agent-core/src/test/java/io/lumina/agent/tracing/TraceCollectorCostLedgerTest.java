package io.lumina.agent.tracing;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * TraceCollector 把步骤同步进成本账本 单元测试
 *
 * <p>固定住：账本出口与 Trace 落库在同一条按序执行的链上、Trace 行先落；只有账本出口时照常同步；
 * 账本同步抛异常不影响 Trace 落库与收尾；没注册出口时什么都不做。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class TraceCollectorCostLedgerTest {

    /** 记录调用顺序的出口 */
    static final class RecordingTraceSink implements TraceSink {
        final List<String> calls = new CopyOnWriteArrayList<>();
        volatile RuntimeException failure;

        @Override
        public void save(TraceContext ctx) {
            calls.add("trace:" + ctx.getSteps().size());
            if (failure != null) {
                throw failure;
            }
        }
    }

    static final class RecordingCostSpanSink implements CostSpanSink {
        final List<String> calls = new CopyOnWriteArrayList<>();
        volatile RuntimeException failure;

        @Override
        public void sync(TraceContext ctx) {
            calls.add("ledger:" + ctx.getSteps().size());
            if (failure != null) {
                throw failure;
            }
        }
    }

    private TraceCollector collector;
    private final RecordingTraceSink traceSink = new RecordingTraceSink();
    private final RecordingCostSpanSink costSpanSink = new RecordingCostSpanSink();

    @BeforeEach
    void setUp() {
        collector = new TraceCollector(new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        collector.clearCurrentContext();
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 5_000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private TraceContext execution() {
        TraceContext ctx = collector.startTrace("主 Agent");
        collector.recordReasoningStep(ctx, 100, 20);
        return ctx;
    }

    @Test
    void ledgerIsSyncedAfterTheTraceRowOnEveryPersist() {
        ReflectionTestUtils.setField(collector, "traceSink", traceSink);
        ReflectionTestUtils.setField(collector, "costSpanSink", costSpanSink);

        TraceContext ctx = execution();
        collector.finishTrace(ctx);

        await(() -> costSpanSink.calls.size() == 1);
        // Trace 行先落，账本后同步；读的是同一份步骤
        assertThat(traceSink.calls).containsExactly("trace:1");
        assertThat(costSpanSink.calls).containsExactly("ledger:1");
    }

    @Test
    void ledgerIsSyncedEvenWithoutTraceSink() {
        ReflectionTestUtils.setField(collector, "costSpanSink", costSpanSink);

        collector.finishTrace(execution());

        await(() -> costSpanSink.calls.size() == 1);
        assertThat(costSpanSink.calls).containsExactly("ledger:1");
    }

    @Test
    void ledgerFailureDoesNotBreakTracePersistenceOrCompletion() {
        ReflectionTestUtils.setField(collector, "traceSink", traceSink);
        ReflectionTestUtils.setField(collector, "costSpanSink", costSpanSink);
        costSpanSink.failure = new IllegalStateException("账本写不进去");

        TraceContext ctx = execution();
        assertThatCode(() -> collector.finishTrace(ctx)).doesNotThrowAnyException();

        await(() -> traceSink.calls.size() == 1);
        assertThat(traceSink.calls).containsExactly("trace:1");
    }

    @Test
    void traceFailureDoesNotStopTheLedgerSync() {
        ReflectionTestUtils.setField(collector, "traceSink", traceSink);
        ReflectionTestUtils.setField(collector, "costSpanSink", costSpanSink);
        traceSink.failure = new IllegalStateException("Trace 写不进去");

        TraceContext ctx = execution();
        assertThatCode(() -> collector.finishTrace(ctx)).doesNotThrowAnyException();

        await(() -> costSpanSink.calls.size() == 1);
        assertThat(costSpanSink.calls).containsExactly("ledger:1");
    }

    @Test
    void withoutAnySinkNothingHappens() {
        TraceContext ctx = execution();

        assertThatCode(() -> collector.finishTrace(ctx)).doesNotThrowAnyException();
        assertThat(ctx.getStatus()).isEqualTo(TraceContext.STATUS_INTERRUPTED);
    }
}
