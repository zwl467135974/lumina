package io.lumina.agent.service;

import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.policy.PolicyContext;
import io.lumina.agent.policy.PolicyEvaluator;
import reactor.core.publisher.Flux;

import java.util.List;

/**
 * 策略求值（D6）：把启用的策略规则作用到 Agent 的输入与输出上
 *
 * <p>同步路径用 {@link #applyInput} / {@link #applyOutput}；流式路径用 {@link #gateStream} 套一层闸门
 * （回扣缓冲、扣留、中断、脱敏）。求值结果记审计（模块 {@code policy}、动作 {@code APPLY}，只记规则与命中次数，
 * 不记原文）与指标。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface PolicyEvaluationService {

    /**
     * 输入侧：按 {@code REDACT_INPUT} 规则脱敏（没有规则或没命中时原样返回）
     */
    String applyInput(Long agentId, String text);

    /**
     * 输出侧（同步路径）：扣留 &gt; 中断 &gt; 脱敏；没有规则或没命中时原样返回
     */
    PolicyOutcome applyOutput(Long agentId, String text, PolicyContext ctx);

    /**
     * 输出侧（流式路径）：给引擎的流式分片套上策略闸门；没有输出侧规则时原样返回上游
     */
    Flux<StreamChunk> gateStream(Flux<StreamChunk> upstream, Long agentId, PolicyContext ctx);

    /**
     * 同步输出的求值结果
     *
     * @param text        给调用方的文本（脱敏 / 截断加说明 / 扣留占位文本）
     * @param suppressed  是否扣留整段
     * @param reviewId    扣留时的复核单号
     * @param interrupted 是否中断
     * @param redacted    是否有脱敏命中
     * @param applied     每条命中规则的命中次数
     */
    record PolicyOutcome(String text, boolean suppressed, String reviewId, boolean interrupted, boolean redacted,
                         List<PolicyEvaluator.Applied> applied) {
    }
}
