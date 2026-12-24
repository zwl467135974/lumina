package io.lumina.agent.tracing;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 推理链执行中可见：开始执行即落库、按步骤刷新（节流）、收尾闭合
 *
 * <p>落库在异步线程上执行，断言一律等到落库条数到位再做；每一步之间等上一次落库完成，
 * 这样"第 N 次落库看到的步骤数"才是确定的。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class TraceCollectorLiveProgressTest {

    /** 记下每次落库看到的「状态:步骤数」，并统计同时在写的最大条数 */
    static final class RecordingSink implements TraceSink {
        final List<String> saved = new CopyOnWriteArrayList<>();
        final AtomicInteger calls = new AtomicInteger();
        final AtomicInteger inFlight = new AtomicInteger();
        final AtomicInteger maxInFlight = new AtomicInteger();
        volatile Consumer<TraceContext> onEntry;

        @Override
        public void save(TraceContext ctx) {
            if (onEntry != null) {
                onEntry.accept(ctx);
            }
            int current = inFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(current, Math::max);
            try {
                saved.add(ctx.getStatus() + ":" + ctx.snapshotSteps().size());
            } finally {
                inFlight.decrementAndGet();
            }
        }
    }

    private RecordingSink sink;
    private TraceCollector collector;

    @BeforeEach
    void setUp() {
        sink = new RecordingSink();
        collector = liveCollector(0L);
    }

    private TraceCollector liveCollector(long flushIntervalMs) {
        TraceCollector instance = new TraceCollector(new ObjectMapper());
        ReflectionTestUtils.setField(instance, "traceSink", sink);
        ReflectionTestUtils.setField(instance, "liveProgress", true);
        ReflectionTestUtils.setField(instance, "progressFlushIntervalMs", flushIntervalMs);
        return instance;
    }

    private void awaitSaved(int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (sink.saved.size() < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertThat(sink.saved).hasSize(expected);
    }

    private static TraceContext runningContext() {
        TraceContext ctx = new TraceContext();
        ctx.setAgentName("assistant");
        ctx.setInputText("你好");
        return ctx;
    }

    @Test
    void traceRunningPersistsTheRunningRow() throws Exception {
        TraceContext ctx = runningContext();

        collector.traceRunning(ctx);

        awaitSaved(1);
        assertThat(sink.saved).containsExactly("RUNNING:0");
        assertThat(ctx.isRowStarted()).isTrue();
        assertThat(ctx.isTerminal()).isFalse();
    }

    @Test
    void everyStepRefreshesTheRunningRow() throws Exception {
        TraceContext ctx = runningContext();
        collector.traceRunning(ctx);
        awaitSaved(1);

        collector.recordReasoningStep(ctx, 10, 5);
        awaitSaved(2);
        collector.recordToolStep(ctx, "search", "{\"q\":1}", "命中 2 条", 12);
        awaitSaved(3);

        assertThat(sink.saved).containsExactly("RUNNING:0", "RUNNING:1", "RUNNING:2");
        assertThat(ctx.getTotalTokens()).isEqualTo(15);
    }

    @Test
    void progressFlushesAreThrottledButTheFinalWriteNeverIs() throws Exception {
        collector = liveCollector(60_000L);
        TraceContext ctx = runningContext();
        collector.traceRunning(ctx);
        awaitSaved(1);

        collector.recordReasoningStep(ctx, 10, 5);
        collector.recordReasoningStep(ctx, 10, 5);
        collector.recordToolStep(ctx, "search", "{}", "ok", 12);
        Thread.sleep(200);
        // 三步都落在节流窗口内：执行中的那一行不再刷新
        assertThat(sink.saved).hasSize(1);

        ctx.markSuccess("完成");
        collector.finishTrace(ctx);

        awaitSaved(2);
        assertThat(sink.saved.get(1)).isEqualTo("SUCCESS:3");
        assertThat(ctx.getOutputText()).isEqualTo("完成");
    }

    @Test
    void flushNowBypassesTheThrottle() throws Exception {
        collector = liveCollector(60_000L);
        TraceContext ctx = runningContext();
        collector.traceRunning(ctx);
        awaitSaved(1);
        collector.recordReasoningStep(ctx, 10, 5);
        Thread.sleep(100);
        // 节流窗口内：记了一步也不刷新
        assertThat(sink.saved).hasSize(1);

        // 工具开始执行（等审批时执行停在这里）：立刻刷新，推理步骤要已经在页面上
        collector.flushProgressNow(ctx);

        awaitSaved(2);
        assertThat(sink.saved.get(1)).isEqualTo("RUNNING:1");
    }

    @Test
    void finishClosesAStillRunningTraceAsInterrupted() throws Exception {
        TraceContext ctx = runningContext();
        collector.traceRunning(ctx);
        awaitSaved(1);

        // 流被取消 / 连接断开：没有人标记成功或失败
        collector.finishTrace(ctx);

        awaitSaved(2);
        assertThat(sink.saved.get(1)).startsWith("INTERRUPTED:");
        assertThat(ctx.getStatus()).isEqualTo(TraceContext.STATUS_INTERRUPTED);
        assertThat(ctx.getOutputText()).contains("结果未知");
        assertThat(ctx.getFinishedAt()).isGreaterThan(0L);
        assertThat(ctx.getDurationMs()).isGreaterThan(0L);
    }

    @Test
    void aTerminalStatusIsNeverDowngraded() throws Exception {
        TraceContext ctx = runningContext();
        collector.traceRunning(ctx);
        awaitSaved(1);

        ctx.markSuccess("完成");
        collector.finishTrace(ctx);

        awaitSaved(2);
        assertThat(sink.saved.get(1)).isEqualTo("SUCCESS:0");
        assertThat(ctx.getOutputText()).isEqualTo("完成");
    }

    @Test
    void liveProgressOffWritesOnlyTheFinalRow() throws Exception {
        ReflectionTestUtils.setField(collector, "liveProgress", false);
        TraceContext ctx = runningContext();

        collector.traceRunning(ctx);
        collector.recordReasoningStep(ctx, 10, 5);
        Thread.sleep(200);
        assertThat(sink.saved).isEmpty();

        ctx.markSuccess("完成");
        collector.finishTrace(ctx);

        awaitSaved(1);
        assertThat(sink.saved).containsExactly("SUCCESS:1");
        assertThat(ctx.isRowStarted()).isFalse();
    }

    @Test
    void withoutASinkNothingHappens() {
        ReflectionTestUtils.setField(collector, "traceSink", null);
        TraceContext ctx = runningContext();

        collector.traceRunning(ctx);
        collector.recordReasoningStep(ctx, 10, 5);
        collector.finishTrace(ctx);

        assertThat(ctx.getStatus()).isEqualTo(TraceContext.STATUS_INTERRUPTED);
        assertThat(sink.saved).isEmpty();
    }

    @Test
    void writesAreSerializedSoNoOlderWriteCanLandLast() throws Exception {
        // 第一笔写卡住：后面的刷新与收尾都排它后面，谁也不能越过谁
        CountDownLatch release = new CountDownLatch(1);
        sink.onEntry = ctx -> {
            if (sink.calls.getAndIncrement() == 0) {
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        TraceContext ctx = runningContext();
        collector.traceRunning(ctx);
        collector.recordReasoningStep(ctx, 10, 5);
        collector.recordToolStep(ctx, "search", "{}", "ok", 12);
        ctx.markSuccess("完成");
        collector.finishTrace(ctx);
        Thread.sleep(200);
        assertThat(sink.saved).isEmpty();

        release.countDown();

        awaitSaved(4);
        assertThat(sink.maxInFlight.get()).isEqualTo(1);
        // 每一笔读到的都是写下那一刻的最新状态：最后一笔是终态 + 全部步骤
        assertThat(sink.saved).containsExactly("SUCCESS:2", "SUCCESS:2", "SUCCESS:2", "SUCCESS:2");
    }

    @Test
    void aFailedWriteDoesNotBreakTheChain() throws Exception {
        sink.onEntry = ctx -> {
            if (sink.calls.getAndIncrement() == 0) {
                throw new IllegalStateException("数据库不可用");
            }
        };
        TraceContext ctx = runningContext();

        collector.traceRunning(ctx);
        collector.recordReasoningStep(ctx, 10, 5);
        ctx.markSuccess("完成");
        collector.finishTrace(ctx);

        awaitSaved(2);
        assertThat(sink.calls.get()).isEqualTo(3);
        assertThat(sink.saved.get(1)).isEqualTo("SUCCESS:1");
    }
}
