package io.lumina.agent.tracing;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.lumina.agent.infrastructure.entity.CostSpanDO;
import io.lumina.agent.infrastructure.mapper.CostSpanMapper;
import io.lumina.agent.service.CostService;
import io.lumina.agent.util.TokenEstimator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * CostSpanSink 实现——把推理链步骤计价后写入 lumina_cost_span
 *
 * <p>账本与 Trace 步骤同源：{@link TraceContext} 里每完成一步，这里同步一步。逐个步骤插入、以
 * {@code (trace_uuid, seq)} 唯一键兜底幂等——不用"已同步到第几步"的水位，因为并行的模型 / 工具调用
 * 可能乱序完成（第 5 步先于第 4 步落账，水位会把第 4 步永远漏掉）。
 *
 * <p>容错：某一步写失败，这一步不算已同步，下一次同步（按步骤刷新 / 收尾）会补上。计价在写入时做，
 * 单价快照随行保存——之后改价不改历史。
 *
 * <p>在 TraceCollector 的异步线程中调用，与 Trace 落库同一条按序执行的链。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DbCostSpanSink implements CostSpanSink {

    private static final String STEP_REASONING = "REASONING";
    private static final String STEP_TOOL_CALL = "TOOL_CALL";
    private static final String SPAN_MODEL = "MODEL";
    private static final String SPAN_TOOL = "TOOL";

    private final CostSpanMapper costSpanMapper;
    private final CostService costService;

    /** 每个执行的同步进度；长时间没有新步骤的自动过期（过期后重复同步由唯一键兜住） */
    private final Cache<String, SyncState> syncedSteps = Caffeine.newBuilder()
            .maximumSize(100_000)
            .expireAfterAccess(Duration.ofMinutes(30))
            .build();

    /** 一个执行的同步进度 */
    private static final class SyncState {
        /** 已进账本（或确定不进账本）的步骤序号 */
        private final Set<Integer> seqs = ConcurrentHashMap.newKeySet();
        /** 执行已收尾：之后的同步没有新东西可写 */
        private volatile boolean completed;
    }

    /** 查价结果的短缓存：一次执行里同一种模型会连续调用多次，不必每步都查库；改价一分钟内生效 */
    private final Cache<String, CostService.Quote> quotes = Caffeine.newBuilder()
            .maximumSize(1_000)
            .expireAfterWrite(Duration.ofMinutes(1))
            .build();

    @Override
    public void sync(TraceContext ctx) {
        String traceUuid = ctx.getTraceUuid();
        SyncState state = syncedSteps.get(traceUuid, key -> new SyncState());
        // 收尾之后还会再来一次同步：最后一步的进度刷新排在收尾的落库后面执行，写下时执行已经结束——
        // 那一次就把这一笔标成完成，后面的同步直接跳过（真实进程里每次执行都把全部步骤再插一遍、靠唯一键失败）
        if (state.completed) {
            return;
        }

        for (TraceStep step : ctx.snapshotSteps()) {
            if (state.seqs.contains(step.getSeq())) {
                continue;
            }
            CostSpanDO row = toRow(ctx, step);
            if (row != null) {
                try {
                    costSpanMapper.insert(row);
                } catch (DuplicateKeyException e) {
                    // 这一步已经在账本里（同一步骤重复同步）：幂等
                }
            }
            // 写成功（或这一步确定不进账本）才算处理过；写失败时异常向上抛，这一步留给下一次同步。
            // 还没有用量的推理步骤可能只是模型还没回报（调用进行中时刷新进度）：不记为已处理，下次同步再看
            if (!isAwaitingUsage(step)) {
                state.seqs.add(step.getSeq());
            }
        }

        if (ctx.isTerminal()) {
            state.completed = true;
        }
    }

    /** 推理步骤开始后、模型回报用量前 */
    private static boolean isAwaitingUsage(TraceStep step) {
        return STEP_REASONING.equals(step.getType())
                && step.getPromptTokens() == null && step.getCompletionTokens() == null;
    }

    /** 推理步骤 → 模型调用；工具步骤 → 工具调用；检索 / 记忆注入 / 汇总这类没有计费单元的步骤不进账本 */
    private CostSpanDO toRow(TraceContext ctx, TraceStep step) {
        if (STEP_REASONING.equals(step.getType())) {
            return modelRow(ctx, step);
        }
        if (STEP_TOOL_CALL.equals(step.getType())) {
            return toolRow(ctx, step);
        }
        return null;
    }

    private CostSpanDO modelRow(TraceContext ctx, TraceStep step) {
        int input = nz(step.getPromptTokens());
        int output = nz(step.getCompletionTokens());
        // 没有可计价的用量（调用失败、模型没回报用量）：账本里没有这一笔
        if (input <= 0 && output <= 0) {
            return null;
        }
        int cached = Math.max(0, Math.min(nz(step.getCachedTokens()), input));
        String provider = step.getProvider();
        String modelName = step.getModel();
        CostService.Quote quote = quotes.get(provider + "\u0000" + modelName,
                key -> costService.quote(provider, modelName));

        CostSpanDO row = baseRow(ctx, step);
        row.setSpanType(SPAN_MODEL);
        row.setCallerType(callerTypeOf(ctx, step));
        row.setCallerName(callerNameOf(ctx, step));
        // 记模型实际用的协议与名称（归因不到时为空，不写成 default——查价才走 default）
        row.setProvider(provider);
        row.setModelName(modelName);
        row.setInputTokens(input);
        row.setCachedTokens(cached);
        row.setOutputTokens(output);
        row.setSuccess(1);
        row.setInputPrice(quote.inputPrice());
        row.setCachedPrice(quote.cachedPrice());
        row.setOutputPrice(quote.outputPrice());
        row.setCost(costService.calculateCost(quote, input, cached, output));
        row.setPricingSource(quote.source());
        return row;
    }

    private CostSpanDO toolRow(TraceContext ctx, TraceStep step) {
        CostSpanDO row = baseRow(ctx, step);
        row.setSpanType(SPAN_TOOL);
        row.setCallerType(callerTypeOf(ctx, step));
        row.setCallerName(callerNameOf(ctx, step));
        row.setToolName(step.getToolName());
        row.setInputTokens(0);
        row.setCachedTokens(0);
        row.setOutputTokens(0);
        row.setInputChars(step.getInputChars());
        row.setResultChars(step.getOutputChars());
        row.setEstTokens(estimateTokens(step));
        row.setSuccess(Boolean.FALSE.equals(step.getSuccess()) ? 0 : 1);
        row.setCost(BigDecimal.ZERO);
        row.setPricingSource(CostSpanDO.PRICING_NOT_APPLICABLE);
        return row;
    }

    private CostSpanDO baseRow(TraceContext ctx, TraceStep step) {
        CostSpanDO row = new CostSpanDO();
        row.setTraceUuid(ctx.getTraceUuid());
        row.setSeq(step.getSeq());
        row.setAgentId(ctx.getAgentId());
        row.setAgentName(ctx.getAgentName());
        row.setConversationUuid(ctx.getConversationUuid());
        row.setTaskUuid(ctx.getTaskUuid());
        row.setDurationMs(step.getDurationMs());
        row.setCostDate(LocalDate.now());
        row.setTenantId(ctx.getTenantId() != null ? ctx.getTenantId() : 0L);
        row.setUserId(ctx.getCreateBy());
        row.setCreateTime(LocalDateTime.now());
        return row;
    }

    /** 主 Agent 与回填行不记名称（就是归属 Agent 本身）；子 Agent、内部调用记下是谁 */
    private static String callerNameOf(TraceContext ctx, TraceStep step) {
        return TraceStep.ACTOR_MAIN.equals(callerTypeOf(ctx, step)) ? null : step.getActor();
    }

    /** 步骤上没写执行者类型时按 Trace 判断：内部 LLM 调用的 Trace 整条都是内部调用，其余算主 Agent */
    private static String callerTypeOf(TraceContext ctx, TraceStep step) {
        if (step.getActorType() != null) {
            return step.getActorType();
        }
        return TraceContext.AGENT_TYPE_INTERNAL_LLM.equals(ctx.getAgentType())
                ? TraceStep.ACTOR_INTERNAL_LLM : TraceStep.ACTOR_MAIN;
    }

    /**
     * 工具结果占用上下文的估算 token：步骤上只留了截断到 500 字符的文本，按"估算值 × 完整长度 / 截断长度"放大
     *
     * <p>只是估算（ADR-004：估算值不用于计费），用来比较各工具谁更占上下文；不进成本。
     */
    static int estimateTokens(TraceStep step) {
        String sample = step.getOutput();
        int estimated = TokenEstimator.estimateTokens(sample);
        int resultChars = nz(step.getOutputChars());
        if (sample != null && !sample.isEmpty() && resultChars > sample.length()) {
            estimated = (int) Math.ceil((double) estimated * resultChars / sample.length());
        }
        return estimated;
    }

    private static int nz(Integer value) {
        return value != null ? value : 0;
    }
}
