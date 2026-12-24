package io.lumina.agent.tracing;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link TraceContext} 的状态闭合
 *
 * <p>开始执行就落库之后，"执行中"成了一个会被读到的状态：收尾时必须有确定的终态，
 * 而且已有的终态不能被"中断"覆盖——否则一次成功的执行会被显示成中断。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class TraceContextStatusTest {

    @Test
    void aFreshContextIsRunning() {
        TraceContext ctx = new TraceContext();

        assertThat(ctx.getStatus()).isEqualTo(TraceContext.STATUS_RUNNING);
        assertThat(ctx.isTerminal()).isFalse();
        assertThat(ctx.getFinishedAt()).isZero();
    }

    @Test
    void markInterruptedClosesARunningTrace() {
        TraceContext ctx = new TraceContext();

        ctx.markInterrupted("执行未正常结束，结果未知");

        assertThat(ctx.getStatus()).isEqualTo(TraceContext.STATUS_INTERRUPTED);
        assertThat(ctx.isTerminal()).isTrue();
        assertThat(ctx.getOutputText()).isEqualTo("执行未正常结束，结果未知");
        assertThat(ctx.getFinishedAt()).isPositive();
        assertThat(ctx.getDurationMs()).isEqualTo(ctx.getFinishedAt() - ctx.getStartedAt());
    }

    @Test
    void markInterruptedNeverOverridesATerminalStatus() {
        TraceContext ctx = new TraceContext();
        ctx.markSuccess("完成");

        ctx.markInterrupted("不该覆盖");
        ctx.closeIfStillRunning("不该覆盖");

        assertThat(ctx.getStatus()).isEqualTo(TraceContext.STATUS_SUCCESS);
        assertThat(ctx.getOutputText()).isEqualTo("完成");
    }

    @Test
    void markFailedIsTerminalToo() {
        TraceContext ctx = new TraceContext();
        ctx.markFailed("模型超时");

        ctx.closeIfStillRunning("不该覆盖");

        assertThat(ctx.getStatus()).isEqualTo(TraceContext.STATUS_FAILED);
        assertThat(ctx.getOutputText()).isEqualTo("模型超时");
    }

    @Test
    void closeIfStillRunningOnlyClosesARunningTrace() {
        TraceContext running = new TraceContext();
        running.closeIfStillRunning("连接断开");
        assertThat(running.getStatus()).isEqualTo(TraceContext.STATUS_INTERRUPTED);

        TraceContext finished = new TraceContext();
        finished.markSuccess("完成");
        finished.closeIfStillRunning("连接断开");
        assertThat(finished.getStatus()).isEqualTo(TraceContext.STATUS_SUCCESS);
    }

    @Test
    void snapshotStepsIsACopyTheWriterCanIterateWhileStepsKeepArriving() {
        TraceContext ctx = new TraceContext();
        ctx.addStep(finishedStep(ctx));

        List<TraceStep> snapshot = ctx.snapshotSteps();
        ctx.addStep(finishedStep(ctx));

        assertThat(snapshot).hasSize(1);
        assertThat(ctx.snapshotSteps()).hasSize(2);
        assertThat(ctx.getTotalTokens()).isEqualTo(8);
    }

    @Test
    void queuePersistChainsInArrivalOrder() {
        TraceContext ctx = new TraceContext();
        CompletableFuture<Void> first = new CompletableFuture<>();
        CompletableFuture<Void> second = new CompletableFuture<>();
        CompletableFuture<Void> third = new CompletableFuture<>();

        // 返回的是上一笔的完成标记：第一笔前面没有在途的落库，之后依次成链
        assertThat(ctx.queuePersist(first)).isNull();
        assertThat(ctx.queuePersist(second)).isSameAs(first);
        assertThat(ctx.queuePersist(third)).isSameAs(second);
    }

    private static TraceStep finishedStep(TraceContext ctx) {
        TraceStep step = ctx.newStep("REASONING", "LLM 推理");
        step.setPromptTokens(3);
        step.setCompletionTokens(1);
        step.finish();
        return step;
    }
}
