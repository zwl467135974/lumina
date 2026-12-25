package io.lumina.agent.engine.impl;

import io.agentscope.core.message.Msg;
import io.agentscope.core.model.ChatUsage;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.tracing.TraceContext;
import io.lumina.agent.tracing.TraceStep;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.when;

/**
 * 执行结果的 token 用量以推理链逐步合计为准 单元测试
 *
 * <p>固定住：响应上只带最后一次模型调用的用量，多轮执行（推理 → 工具 → 推理…、子 Agent、续写）
 * 要报各次调用之和——与成本账本同源；没有 Trace 或 Trace 没记到用量时退回响应上的用量。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class DefaultAgentExecutionEngineUsageTest {

    /** 只用到两个纯函数：不构造引擎（依赖多），用"调用真实方法"的替身 */
    private final DefaultAgentExecutionEngine engine = mock(DefaultAgentExecutionEngine.class,
            withSettings().defaultAnswer(CALLS_REAL_METHODS));

    private static Msg responseWithUsage(int input, int output) {
        Msg msg = mock(Msg.class);
        when(msg.getChatUsage()).thenReturn(ChatUsage.builder().inputTokens(input).outputTokens(output).build());
        return msg;
    }

    private static TraceStep stepWithTokens(int input, int output) {
        TraceStep step = new TraceStep();
        step.setPromptTokens(input);
        step.setCompletionTokens(output);
        return step;
    }

    @Test
    void traceTotalsWinOverTheLastResponseUsage() {
        TraceContext ctx = new TraceContext();
        ctx.addStep(stepWithTokens(1000, 100));
        ctx.addStep(stepWithTokens(1400, 80));

        ExecuteResult.TokenUsage usage = engine.extractTokenUsage(responseWithUsage(1400, 80), ctx);

        assertThat(usage.getPromptTokens()).isEqualTo(2400);
        assertThat(usage.getCompletionTokens()).isEqualTo(180);
        assertThat(usage.getTotalTokens()).isEqualTo(2580);
    }

    @Test
    void fallsBackToResponseUsageWithoutTraceOrWithoutTraceTotals() {
        ExecuteResult.TokenUsage withoutTrace = engine.extractTokenUsage(responseWithUsage(30, 7), null);
        assertThat(withoutTrace.getPromptTokens()).isEqualTo(30);
        assertThat(withoutTrace.getTotalTokens()).isEqualTo(37);

        // Trace 在但没记到用量（模型没回报）：仍用响应上的
        ExecuteResult.TokenUsage emptyTrace = engine.extractTokenUsage(responseWithUsage(30, 7), new TraceContext());
        assertThat(emptyTrace.getPromptTokens()).isEqualTo(30);
    }

    @Test
    void finalStreamChunkCarriesTraceTotals() {
        TraceContext ctx = new TraceContext();
        ctx.addStep(stepWithTokens(500, 50));
        ctx.addStep(stepWithTokens(900, 60));
        StreamChunk finalChunk = new StreamChunk("FINAL", "答案", true,
                ExecuteResult.TokenUsage.of(responseWithUsage(900, 60)));

        StreamChunk replaced = DefaultAgentExecutionEngine.withTraceUsage(finalChunk, ctx);

        assertThat(replaced.type()).isEqualTo("FINAL");
        assertThat(replaced.content()).isEqualTo("答案");
        assertThat(replaced.last()).isTrue();
        assertThat(replaced.tokenUsage().getTotalTokens()).isEqualTo(1510);
    }

    @Test
    void chunksWithoutUsageAndEmptyTracesAreLeftAlone() {
        StreamChunk text = new StreamChunk("TEXT_CHUNK", "片段", false);
        assertThat(DefaultAgentExecutionEngine.withTraceUsage(text, new TraceContext())).isSameAs(text);

        StreamChunk fin = new StreamChunk("FINAL", "答案", true, ExecuteResult.TokenUsage.of(responseWithUsage(9, 1)));
        assertThat(DefaultAgentExecutionEngine.withTraceUsage(fin, new TraceContext())).isSameAs(fin);
        assertThat(DefaultAgentExecutionEngine.withTraceUsage(fin, null)).isSameAs(fin);
        assertThat(DefaultAgentExecutionEngine.withTraceUsage(null, new TraceContext())).isNull();
    }
}
