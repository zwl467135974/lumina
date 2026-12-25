package io.lumina.agent.tracing;

import io.lumina.agent.infrastructure.entity.CostSpanDO;
import io.lumina.agent.infrastructure.mapper.CostSpanMapper;
import io.lumina.agent.service.CostService;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DbCostSpanSink 单元测试
 *
 * <p>固定住：推理步骤按（协议 + 模型）查价、带单价快照写入；工具步骤写调用次数与字符数、没有费用；
 * 没有可计价用量的模型调用不进账本；步骤乱序完成不漏；写失败留给下一次同步补；重复同步幂等。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class DbCostSpanSinkTest {

    @Mock
    private CostSpanMapper costSpanMapper;

    @Mock
    private CostService costService;

    private DbCostSpanSink sink;
    private TraceContext ctx;

    @BeforeEach
    void setUp() {
        sink = new DbCostSpanSink(costSpanMapper, costService);
        BaseContext.setTenantId(0L);
        ctx = new TraceContext();
        ctx.setAgentName("主 Agent");
        ctx.setAgentType("ReAct");
        ctx.setAgentId(10L);
        ctx.setTenantId(7L);
        ctx.setCreateBy(42L);
        ctx.setConversationUuid("conv-1");
        ctx.setTaskUuid("task-1");
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static CostService.Quote quote(String source) {
        return new CostService.Quote("openai", "m-a", new BigDecimal("0.010000"), new BigDecimal("0.001000"),
                new BigDecimal("0.030000"), source);
    }

    private void pricing(String source, String cost) {
        when(costService.quote("openai", "m-a")).thenReturn(quote(source));
        when(costService.calculateCost(any(), anyInt(), anyInt(), anyInt())).thenReturn(new BigDecimal(cost));
    }

    private static TraceStep reasoning(int seq, int input, int cached, int output, String actorType, String actor) {
        TraceStep step = new TraceStep();
        step.setSeq(seq);
        step.setType("REASONING");
        step.setPromptTokens(input);
        step.setCachedTokens(cached > 0 ? cached : null);
        step.setCompletionTokens(output);
        step.setDurationMs(150);
        step.setProvider("openai");
        step.setModel("m-a");
        step.setActorType(actorType);
        step.setActor(actor);
        return step;
    }

    private static TraceStep tool(int seq, String name, String output, int outputChars, Boolean success) {
        TraceStep step = new TraceStep();
        step.setSeq(seq);
        step.setType("TOOL_CALL");
        step.setToolName(name);
        step.setOutput(output);
        step.setOutputChars(outputChars);
        step.setInputChars(12);
        step.setSuccess(success);
        step.setActorType(TraceStep.ACTOR_MAIN);
        step.setActor("主 Agent");
        return step;
    }

    private List<CostSpanDO> inserted() {
        ArgumentCaptor<CostSpanDO> captor = ArgumentCaptor.forClass(CostSpanDO.class);
        verify(costSpanMapper, org.mockito.Mockito.atLeast(0)).insert(captor.capture());
        return captor.getAllValues();
    }

    @Test
    void modelStepsArePricedAndWrittenWithSnapshot() {
        pricing(CostSpanDO.PRICING_MATCHED, "0.019600");
        ctx.addStep(reasoning(1, 1000, 600, 500, TraceStep.ACTOR_SUB_AGENT, "市场专家"));

        sink.sync(ctx);

        CostSpanDO row = inserted().get(0);
        assertThat(row.getSpanType()).isEqualTo("MODEL");
        assertThat(row.getTraceUuid()).isEqualTo(ctx.getTraceUuid());
        assertThat(row.getSeq()).isEqualTo(1);
        // 主 Agent 不记名称；子 Agent 记下是谁
        assertThat(row.getCallerType()).isEqualTo(CostSpanDO.CALLER_SUB_AGENT);
        assertThat(row.getCallerName()).isEqualTo("市场专家");
        assertThat(row.getProvider()).isEqualTo("openai");
        assertThat(row.getModelName()).isEqualTo("m-a");
        assertThat(row.getInputTokens()).isEqualTo(1000);
        assertThat(row.getCachedTokens()).isEqualTo(600);
        assertThat(row.getOutputTokens()).isEqualTo(500);
        assertThat(row.getInputPrice()).isEqualByComparingTo("0.010");
        assertThat(row.getCachedPrice()).isEqualByComparingTo("0.001");
        assertThat(row.getOutputPrice()).isEqualByComparingTo("0.030");
        assertThat(row.getCost()).isEqualByComparingTo("0.0196");
        assertThat(row.getPricingSource()).isEqualTo(CostSpanDO.PRICING_MATCHED);
        // 归属来自 Trace 上下文
        assertThat(row.getAgentId()).isEqualTo(10L);
        assertThat(row.getAgentName()).isEqualTo("主 Agent");
        assertThat(row.getConversationUuid()).isEqualTo("conv-1");
        assertThat(row.getTaskUuid()).isEqualTo("task-1");
        assertThat(row.getTenantId()).isEqualTo(7L);
        assertThat(row.getUserId()).isEqualTo(42L);
        assertThat(row.getCostDate()).isEqualTo(LocalDate.now());
        assertThat(row.getDurationMs()).isEqualTo(150L);
        assertThat(row.getSuccess()).isEqualTo(1);
        verify(costService).calculateCost(quote(CostSpanDO.PRICING_MATCHED), 1000, 600, 500);
    }

    @Test
    void mainAgentStepsDoNotRepeatTheAgentName() {
        pricing(CostSpanDO.PRICING_DEFAULT, "0.001");
        ctx.addStep(reasoning(1, 100, 0, 10, TraceStep.ACTOR_MAIN, "主 Agent"));

        sink.sync(ctx);

        CostSpanDO row = inserted().get(0);
        assertThat(row.getCallerType()).isEqualTo(CostSpanDO.CALLER_MAIN);
        assertThat(row.getCallerName()).isNull();
        assertThat(row.getPricingSource()).isEqualTo(CostSpanDO.PRICING_DEFAULT);
    }

    @Test
    void toolStepsCarryCallsAndCharsButNoCost() {
        ctx.addStep(tool(2, "webSearch", "截断的结果", 4000, true));

        sink.sync(ctx);

        CostSpanDO row = inserted().get(0);
        assertThat(row.getSpanType()).isEqualTo("TOOL");
        assertThat(row.getToolName()).isEqualTo("webSearch");
        assertThat(row.getInputTokens()).isZero();
        assertThat(row.getInputChars()).isEqualTo(12);
        assertThat(row.getResultChars()).isEqualTo(4000);
        // 截断样本 5 个 CJK 字符 ≈ 5 token，按完整长度放大：5 × 4000 / 5 = 4000
        assertThat(row.getEstTokens()).isEqualTo(4000);
        assertThat(row.getCost()).isEqualByComparingTo("0");
        assertThat(row.getPricingSource()).isEqualTo(CostSpanDO.PRICING_NOT_APPLICABLE);
        assertThat(row.getSuccess()).isEqualTo(1);
        // 工具没有直接费用：不查价
        verify(costService, never()).quote(any(), any());
    }

    @Test
    void failedToolCallsAreMarkedUnsuccessful() {
        ctx.addStep(tool(3, "httpRequest", "连接超时", 5, false));

        sink.sync(ctx);

        assertThat(inserted().get(0).getSuccess()).isZero();
    }

    @Test
    void stepsWithoutBillableUsageAndNonBillableTypesAreSkipped() {
        ctx.addStep(reasoning(1, 0, 0, 0, TraceStep.ACTOR_MAIN, null));
        TraceStep retrieval = new TraceStep();
        retrieval.setSeq(2);
        retrieval.setType("RETRIEVAL");
        ctx.addStep(retrieval);

        sink.sync(ctx);

        assertThat(inserted()).isEmpty();
        verify(costSpanMapper, never()).insert(any(CostSpanDO.class));
    }

    @Test
    void syncingTwiceDoesNotWriteTheSameStepTwice() {
        pricing(CostSpanDO.PRICING_MATCHED, "0.001");
        ctx.addStep(reasoning(1, 100, 0, 10, TraceStep.ACTOR_MAIN, null));

        sink.sync(ctx);
        sink.sync(ctx);

        verify(costSpanMapper, times(1)).insert(any(CostSpanDO.class));
    }

    @Test
    void stepsCompletingOutOfOrderAreNotSkipped() {
        pricing(CostSpanDO.PRICING_MATCHED, "0.001");
        // 并行调用：第 3 步先于第 2 步完成
        ctx.addStep(reasoning(1, 100, 0, 10, TraceStep.ACTOR_MAIN, null));
        ctx.addStep(reasoning(3, 100, 0, 10, TraceStep.ACTOR_MAIN, null));
        sink.sync(ctx);
        ctx.addStep(reasoning(2, 100, 0, 10, TraceStep.ACTOR_MAIN, null));
        ctx.addStep(tool(4, "webSearch", "ok", 2, true));

        sink.sync(ctx);

        assertThat(inserted()).extracting(CostSpanDO::getSeq).containsExactly(1, 3, 2, 4);
    }

    @Test
    void aFailedWriteIsRetriedOnTheNextSync() {
        pricing(CostSpanDO.PRICING_MATCHED, "0.001");
        ctx.addStep(reasoning(1, 100, 0, 10, TraceStep.ACTOR_MAIN, null));
        doThrow(new IllegalStateException("数据库不可用")).doReturn(1)
                .when(costSpanMapper).insert(any(CostSpanDO.class));

        assertThatThrownBy(() -> sink.sync(ctx)).hasMessage("数据库不可用");
        sink.sync(ctx);

        verify(costSpanMapper, times(2)).insert(any(CostSpanDO.class));
    }

    @Test
    void duplicateKeyMeansTheStepIsAlreadyInTheLedger() {
        pricing(CostSpanDO.PRICING_MATCHED, "0.001");
        ctx.addStep(reasoning(1, 100, 0, 10, TraceStep.ACTOR_MAIN, null));
        ctx.addStep(reasoning(2, 100, 0, 10, TraceStep.ACTOR_MAIN, null));
        doThrow(new DuplicateKeyException("uk_trace_seq")).when(costSpanMapper).insert(any(CostSpanDO.class));

        // 不外抛：这一步已经在账本里，后面的步骤照常写
        sink.sync(ctx);

        verify(costSpanMapper, times(2)).insert(any(CostSpanDO.class));
    }

    @Test
    void syncAfterTheTerminalOneDoesNotWriteAnything() {
        pricing(CostSpanDO.PRICING_MATCHED, "0.001");
        ctx.addStep(reasoning(1, 100, 0, 10, TraceStep.ACTOR_MAIN, null));
        ctx.markSuccess("完成");

        sink.sync(ctx);
        // 收尾之后还会再来一次同步（最后一步的进度刷新排在收尾的落库后面）：不再把写过的步骤插一遍
        sink.sync(ctx);

        verify(costSpanMapper, times(1)).insert(any(CostSpanDO.class));
    }

    @Test
    void reasoningStepWithoutUsageYetIsRevisitedOnTheNextSync() {
        pricing(CostSpanDO.PRICING_MATCHED, "0.001");
        // 调用进行中刷新进度：步骤已经开出来、模型还没回报用量
        TraceStep open = new TraceStep();
        open.setSeq(1);
        open.setType("REASONING");
        open.setProvider("openai");
        open.setModel("m-a");
        open.setActorType(TraceStep.ACTOR_MAIN);
        ctx.addStep(open);
        sink.sync(ctx);
        verify(costSpanMapper, times(0)).insert(any(CostSpanDO.class));

        open.setPromptTokens(100);
        open.setCompletionTokens(10);
        sink.sync(ctx);

        assertThat(inserted()).extracting(CostSpanDO::getSeq).containsExactly(1);
    }

    @Test
    void stepsWithoutActorTypeFallBackToTheTraceKind() {
        pricing(CostSpanDO.PRICING_MATCHED, "0.001");
        TraceContext internal = new TraceContext();
        internal.setAgentType(TraceContext.AGENT_TYPE_INTERNAL_LLM);
        internal.setAgentName("internal_llm:complexity-router");
        TraceStep step = reasoning(1, 100, 0, 10, null, "InternalLlm-complexity-router");
        internal.addStep(step);
        ctx.addStep(reasoning(1, 100, 0, 10, null, "主 Agent"));

        sink.sync(internal);
        sink.sync(ctx);

        List<CostSpanDO> rows = inserted();
        assertThat(rows.get(0).getCallerType()).isEqualTo(CostSpanDO.CALLER_INTERNAL_LLM);
        assertThat(rows.get(0).getCallerName()).isEqualTo("InternalLlm-complexity-router");
        assertThat(rows.get(1).getCallerType()).isEqualTo(CostSpanDO.CALLER_MAIN);
        assertThat(rows.get(1).getCallerName()).isNull();
    }

    @Test
    void cachedTokensAreClampedToInputTokens() {
        pricing(CostSpanDO.PRICING_MATCHED, "0.001");
        ctx.addStep(reasoning(1, 100, 150, 10, TraceStep.ACTOR_MAIN, null));

        sink.sync(ctx);

        verify(costService).calculateCost(any(), eq(100), eq(100), eq(10));
    }

    @Test
    void estimatedTokensScaleTruncatedSamples() {
        TraceStep step = tool(1, "webSearch", "a".repeat(500), 5000, true);

        // 500 个 ASCII 字符 ≈ 125 token，完整长度 5000 → 125 × 10 = 1250
        assertThat(DbCostSpanSink.estimateTokens(step)).isEqualTo(1250);
        // 结果为空：0
        assertThat(DbCostSpanSink.estimateTokens(tool(2, "x", "", 0, true))).isZero();
    }
}
