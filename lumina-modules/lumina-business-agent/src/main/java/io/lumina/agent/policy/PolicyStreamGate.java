package io.lumina.agent.policy;

import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 流式输出的策略闸门（D6）：回扣缓冲 + 扣留 + 中断 + 脱敏
 *
 * <p>上游是引擎的 {@code Flux<StreamChunk>}：正文增量（{@code TEXT_CHUNK}）在前，终态（{@code FINAL} /
 * {@code AGENT_RESULT}，内容是完整文本）在后。闸门按策略规则处理：
 * <ul>
 *   <li><b>回扣缓冲</b>：正文增量先攒在缓冲里，只放行"离末尾至少 holdback 个字符"的前缀——命中片段在被完整看到之前
 *       不会先流到客户端；holdback 取配置值与规则最长关键字长度的较大者（正则规则的最长匹配不要超过 holdback）</li>
 *   <li><b>脱敏</b>：缓冲里的命中片段在放行前替换成脱敏文本</li>
 *   <li><b>中断</b>：缓冲里命中中断规则 → 放行截断前（已脱敏）的部分，发一条带中断说明的终态分片，取消上游</li>
 *   <li><b>扣留</b>：存在扣留规则时正文增量一律不放行，等终态分片到了对完整文本求值——命中就换成占位文本
 *       （由 {@link Handler#onSuppressed} 记下被扣留的完整内容并返回占位文本），没命中才把完整文本作为终态下发</li>
 *   <li>其它分片（工具调用、RAG 来源…）原样通过；<b>思考增量（REASONING_CHUNK）与正文走同一套规则</b>——
 *       它同样会流到客户端，命中扣留时一并扣住（不下发）、命中中断时在命中处停下</li>
 * </ul>
 * 终态分片的内容是完整文本：下游（落库、记忆、SSE）都以它为准。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class PolicyStreamGate {

    /** 闸门与业务侧的接口：扣留要落台账、中断与脱敏要记审计 / 指标 */
    public interface Handler {

        /**
         * 命中扣留：记下被扣留的完整内容，返回给调用方的占位文本
         */
        String onSuppressed(PolicyRule rule, String fullContent);

        /**
         * 命中中断：返回中断说明文本（拼在截断后的内容后面）
         *
         * @param matchedAt 命中位置（原文下标；不传原文，审计只记规则与位置）
         */
        String onInterrupted(PolicyRule rule, int matchedAt);

        /**
         * 终态求值时命中了脱敏（审计 / 指标用）
         */
        void onRedacted(List<PolicyEvaluator.Applied> applied);
    }

    private PolicyStreamGate() {
    }

    /**
     * 给上游流套上策略闸门
     *
     * @param upstream      引擎的流式分片
     * @param outputRules   输出侧规则（按 sortOrder、id 排好序；为空时原样返回上游）
     * @param holdbackChars 回扣缓冲的字符数
     * @param handler       扣留 / 中断 / 脱敏回调
     */
    public static Flux<StreamChunk> gate(Flux<StreamChunk> upstream, List<PolicyRule> outputRules,
                                         int holdbackChars, Handler handler) {
        if (outputRules == null || outputRules.isEmpty()) {
            return upstream;
        }
        boolean suppressMode = outputRules.stream().anyMatch(r -> r.getEffect() == PolicyEffect.SUPPRESS_OUTPUT);
        int holdback = suppressMode ? Integer.MAX_VALUE : Math.max(holdbackChars, longestKeyword(outputRules) + 8);
        return Flux.create(sink -> {
            final StringBuilder pending = new StringBuilder();
            final StringBuilder pendingReasoning = new StringBuilder();
            final AtomicBoolean stopped = new AtomicBoolean(false);
            final Disposable[] sub = new Disposable[1];
            sub[0] = upstream.subscribe(chunk -> {
                if (stopped.get()) {
                    return;
                }
                String type = chunk.type();
                boolean terminal = StreamEventType.FINAL.equals(type) || StreamEventType.AGENT_RESULT.equals(type);
                if (terminal) {
                    // 终态分片不带思考内容：先把扣着没放行的思考尾巴按规则处理掉（扣留模式下思考已在增量期丢弃）
                    if (!suppressMode && pendingReasoning.length() > 0) {
                        PolicyEvaluator.Evaluation rev = PolicyEvaluator.evaluateOutput(pendingReasoning.toString(), outputRules);
                        if (rev.interrupted()) {
                            if (!rev.redactedText().isEmpty()) {
                                sink.next(new StreamChunk(StreamEventType.REASONING_CHUNK, rev.redactedText(), false));
                            }
                            stopped.set(true);
                            sink.next(new StreamChunk(StreamEventType.FINAL,
                                    handler.onInterrupted(rev.interruptRule(), rev.interruptAt()), true, chunk.tokenUsage()));
                            sink.complete();
                            dispose(sub[0]);
                            return;
                        }
                        if (rev.redacted()) {
                            handler.onRedacted(rev.applied());
                            sink.next(new StreamChunk(StreamEventType.REASONING_CHUNK, rev.redactedText(), false));
                        } else {
                            sink.next(new StreamChunk(StreamEventType.REASONING_CHUNK, pendingReasoning.toString(), false));
                        }
                    }
                    String full = chunk.content() == null ? "" : chunk.content();
                    PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateOutput(full, outputRules);
                    StreamChunk out;
                    if (ev.suppressed()) {
                        out = new StreamChunk(type, handler.onSuppressed(ev.suppressRule(), full), true, chunk.tokenUsage());
                    } else if (ev.interrupted()) {
                        out = new StreamChunk(type, ev.redactedText() + handler.onInterrupted(ev.interruptRule(), ev.interruptAt()),
                                true, chunk.tokenUsage());
                    } else {
                        if (ev.redacted()) {
                            handler.onRedacted(ev.applied());
                            out = new StreamChunk(type, ev.redactedText(), true, chunk.tokenUsage());
                        } else {
                            out = chunk;
                        }
                    }
                    stopped.set(true);
                    sink.next(out);
                    sink.complete();
                    dispose(sub[0]);
                    return;
                }
                boolean reasoning = StreamEventType.REASONING_CHUNK.equals(type);
                if ((StreamEventType.TEXT_CHUNK.equals(type) || reasoning) && chunk.content() != null && !chunk.content().isEmpty()) {
                    StringBuilder buffer = reasoning ? pendingReasoning : pending;
                    buffer.append(chunk.content());
                    if (suppressMode) {
                        // 扣留模式：正文与思考增量都不放行（思考不参与终态，直接丢弃），等终态对完整文本求值
                        return;
                    }
                    PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateOutput(buffer.toString(), outputRules);
                    if (ev.interrupted()) {
                        String notice = handler.onInterrupted(ev.interruptRule(), ev.interruptAt());
                        stopped.set(true);
                        if (reasoning) {
                            // 思考通道命中：先把截断并脱敏后的思考前缀放行，终态就是中断说明（还没有回答正文）
                            if (!ev.redactedText().isEmpty()) {
                                sink.next(new StreamChunk(type, ev.redactedText(), false));
                            }
                            sink.next(new StreamChunk(StreamEventType.FINAL, notice, true, null));
                        } else {
                            sink.next(new StreamChunk(StreamEventType.FINAL, ev.redactedText() + notice, true, null));
                        }
                        sink.complete();
                        dispose(sub[0]);
                        return;
                    }
                    if (ev.redacted()) {
                        buffer.setLength(0);
                        buffer.append(ev.redactedText());
                    }
                    int safe = buffer.length() - holdback;
                    if (safe > 0) {
                        sink.next(new StreamChunk(type, buffer.substring(0, safe), false));
                        buffer.delete(0, safe);
                    }
                    return;
                }
                sink.next(chunk);
            }, error -> {
                if (stopped.compareAndSet(false, true)) {
                    sink.error(error);
                }
            }, () -> {
                if (!stopped.compareAndSet(false, true)) {
                    return;
                }
                // 上游没有终态分片就结束了（如只调了工具）：把攒着的思考与文本按终态求值一次
                if (!suppressMode && pendingReasoning.length() > 0) {
                    PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateOutput(pendingReasoning.toString(), outputRules);
                    if (!ev.redactedText().isEmpty()) {
                        sink.next(new StreamChunk(StreamEventType.REASONING_CHUNK, ev.redactedText(), false));
                    }
                    if (ev.interrupted()) {
                        sink.next(new StreamChunk(StreamEventType.FINAL,
                                handler.onInterrupted(ev.interruptRule(), ev.interruptAt()), true, null));
                        sink.complete();
                        return;
                    }
                }
                if (pending.length() > 0) {
                    String full = pending.toString();
                    PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateOutput(full, outputRules);
                    StreamChunk out;
                    if (ev.suppressed()) {
                        out = new StreamChunk(StreamEventType.FINAL, handler.onSuppressed(ev.suppressRule(), full), true, null);
                    } else if (ev.interrupted()) {
                        out = new StreamChunk(StreamEventType.FINAL, ev.redactedText() + handler.onInterrupted(ev.interruptRule(), ev.interruptAt()), true, null);
                    } else {
                        if (ev.redacted()) {
                            handler.onRedacted(ev.applied());
                        }
                        out = new StreamChunk(StreamEventType.FINAL, ev.redactedText(), true, null);
                    }
                    sink.next(out);
                }
                sink.complete();
            });
            // 同步上游（如 Flux.just）在 subscribe 调用里就发完了：订阅句柄拿到之后再补一次取消
            if (stopped.get()) {
                dispose(sub[0]);
            }
            sink.onCancel(() -> dispose(sub[0]));
        });
    }

    private static int longestKeyword(List<PolicyRule> rules) {
        int max = 0;
        for (PolicyRule rule : rules) {
            if (rule.getPatternType() == PolicyPatternType.KEYWORD) {
                max = Math.max(max, rule.getPattern().length());
            }
        }
        return max;
    }

    private static void dispose(Disposable disposable) {
        if (disposable != null && !disposable.isDisposed()) {
            disposable.dispose();
        }
    }
}
