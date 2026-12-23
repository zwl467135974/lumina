package io.lumina.agent.policy;

import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 流式策略闸门单元测试（D6）：回扣缓冲、扣留、中断、脱敏
 *
 * <p>上游模拟引擎的分片序列：正文增量（TEXT_CHUNK）在前，终态（FINAL，内容是完整文本）在后。
 * 固定住：命中片段不会先流出去（跨分片也能拦住）、中断后上游被取消且不再下发、扣留等终态对完整文本求值、
 * 其它分片原样通过。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class PolicyStreamGateTest {

    private static PolicyRule rule(long id, String name, PolicyEffect effect, PolicyPatternType type, String pattern) {
        return PolicyRule.of(id, 1L, name, null, effect, type, pattern, null, null, null, true, (int) id);
    }

    /** 记录回调的处理器 */
    static final class RecordingHandler implements PolicyStreamGate.Handler {
        final List<String> suppressed = new CopyOnWriteArrayList<>();
        final List<String> interrupted = new CopyOnWriteArrayList<>();
        final List<PolicyEvaluator.Applied> redacted = new CopyOnWriteArrayList<>();

        @Override
        public String onSuppressed(PolicyRule rule, String fullContent) {
            suppressed.add(fullContent);
            return "【扣留】" + rule.getName() + ":" + fullContent.length();
        }

        @Override
        public String onInterrupted(PolicyRule rule, int matchedAt) {
            interrupted.add(rule.getName() + "@" + matchedAt);
            return "【中断】" + rule.getName();
        }

        @Override
        public void onRedacted(List<PolicyEvaluator.Applied> applied) {
            redacted.addAll(applied);
        }
    }

    private static StreamChunk text(String content) {
        return new StreamChunk(StreamEventType.TEXT_CHUNK, content, false);
    }

    private static StreamChunk fin(String content, ExecuteResult.TokenUsage usage) {
        return new StreamChunk(StreamEventType.FINAL, content, true, usage);
    }

    private static String textOf(List<StreamChunk> chunks) {
        StringBuilder sb = new StringBuilder();
        for (StreamChunk c : chunks) {
            if (StreamEventType.TEXT_CHUNK.equals(c.type()) || StreamEventType.FINAL.equals(c.type())) {
                sb.append(c.content());
            }
        }
        return sb.toString();
    }

    @Test
    void noRulesReturnTheUpstreamUnchanged() {
        Flux<StreamChunk> upstream = Flux.just(text("a"), fin("a", null));
        assertThat(PolicyStreamGate.gate(upstream, List.of(), 16, new RecordingHandler())).isSameAs(upstream);
    }

    @Test
    void redactionHoldsBackSoTheMatchedSpanNeverLeaksAcrossChunks() {
        PolicyRule phone = rule(1, "手机号", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.PII, "PHONE");
        RecordingHandler handler = new RecordingHandler();
        ExecuteResult.TokenUsage usage = new ExecuteResult.TokenUsage();
        String full = "我的手机号是 13800138000 请查收";

        List<StreamChunk> out = PolicyStreamGate.gate(Flux.just(
                text("我的手机号是 138"),
                text("00138000 请查收"),
                fin(full, usage)), List.of(phone), 16, handler).collectList().block();

        // 下发的每个分片里都没有完整号码；终态是脱敏后的完整文本
        assertThat(out).allSatisfy(c -> assertThat(c.content()).doesNotContain("13800138000"));
        StreamChunk last = out.get(out.size() - 1);
        assertThat(last.type()).isEqualTo(StreamEventType.FINAL);
        assertThat(last.content()).isEqualTo("我的手机号是 ****** 请查收");
        assertThat(last.last()).isTrue();
        assertThat(last.tokenUsage()).isSameAs(usage);
        assertThat(handler.redacted).extracting(PolicyEvaluator.Applied::ruleName).contains("手机号");
    }

    @Test
    void interruptStopsUpstreamAtTheMatchAndNeverEmitsWhatFollows() {
        PolicyRule interrupt = rule(1, "中断", PolicyEffect.INTERRUPT_OUTPUT, PolicyPatternType.KEYWORD, "FORBIDDEN");
        RecordingHandler handler = new RecordingHandler();
        AtomicBoolean upstreamCancelled = new AtomicBoolean(false);
        // 异步上游（与真实引擎流一致：订阅返回之后才来分片），中断时应当被取消
        Flux<StreamChunk> upstream = Flux.create(sink -> {
            sink.next(text("前半段正常内容，"));
            sink.next(text("然后出现 FORBIDDEN"));
            sink.next(text("后面的内容不应该被下发"));
            sink.next(fin("前半段正常内容，然后出现 FORBIDDEN后面的内容不应该被下发", null));
            sink.onCancel(() -> upstreamCancelled.set(true));
        });

        List<StreamChunk> out = PolicyStreamGate.gate(upstream, List.of(interrupt), 8, handler).collectList().block();

        String all = textOf(out);
        assertThat(all).doesNotContain("FORBIDDEN").doesNotContain("后面的内容");
        StreamChunk last = out.get(out.size() - 1);
        assertThat(last.type()).isEqualTo(StreamEventType.FINAL);
        assertThat(last.content()).isEqualTo("前半段正常内容，然后出现 【中断】中断");
        assertThat(handler.interrupted).hasSize(1);
        assertThat(upstreamCancelled).isTrue();
    }

    @Test
    void suppressionWithholdsEverythingUntilTheFullTextIsChecked() {
        PolicyRule suppress = rule(1, "扣留", PolicyEffect.SUPPRESS_OUTPUT, PolicyPatternType.KEYWORD, "WITHHOLD");
        RecordingHandler handler = new RecordingHandler();
        String full = "这是敏感回复 WITHHOLD 不应该给调用方";

        List<StreamChunk> out = PolicyStreamGate.gate(Flux.just(
                text("这是敏感回复 "),
                text("WITHHOLD 不应该给调用方"),
                fin(full, null)), List.of(suppress), 16, handler).collectList().block();

        assertThat(out).hasSize(1);
        StreamChunk only = out.get(0);
        assertThat(only.type()).isEqualTo(StreamEventType.FINAL);
        assertThat(only.content()).isEqualTo("【扣留】扣留:" + full.length());
        assertThat(only.last()).isTrue();
        assertThat(handler.suppressed).containsExactly(full);
    }

    @Test
    void suppressionWithoutAMatchReleasesTheFullTextAtTheEnd() {
        PolicyRule suppress = rule(1, "扣留", PolicyEffect.SUPPRESS_OUTPUT, PolicyPatternType.KEYWORD, "WITHHOLD");
        RecordingHandler handler = new RecordingHandler();

        List<StreamChunk> out = PolicyStreamGate.gate(Flux.just(
                text("正常内容"),
                fin("正常内容", null)), List.of(suppress), 16, handler).collectList().block();

        assertThat(out).hasSize(1);
        assertThat(out.get(0).content()).isEqualTo("正常内容");
        assertThat(handler.suppressed).isEmpty();
    }

    @Test
    void otherChunkTypesPassThroughUntouched() {
        PolicyRule phone = rule(1, "手机号", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.PII, "PHONE");
        StreamChunk tool = new StreamChunk(StreamEventType.TOOL_CALL_START, "{\"tool\":\"echo\"}", false);
        StreamChunk rag = new StreamChunk(StreamEventType.RAG_SOURCES, "[{\"doc\":\"d1\"}]", false);

        List<StreamChunk> out = PolicyStreamGate.gate(Flux.just(tool, rag, text("回答"), fin("回答", null)),
                List.of(phone), 16, new RecordingHandler()).collectList().block();

        assertThat(out.get(0)).isSameAs(tool);
        assertThat(out.get(1)).isSameAs(rag);
        assertThat(out.get(out.size() - 1).content()).isEqualTo("回答");
    }

    @Test
    void reasoningDeltasGoThroughTheSameRules() {
        PolicyRule phone = rule(1, "手机号", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.PII, "PHONE");
        PolicyRule suppress = rule(2, "扣留", PolicyEffect.SUPPRESS_OUTPUT, PolicyPatternType.KEYWORD, "WITHHOLD");
        StreamChunk think = new StreamChunk(StreamEventType.REASONING_CHUNK, "用户要输出手机号 13800138000", false);

        // 脱敏：思考增量里的号码也被替换
        List<StreamChunk> redacted = PolicyStreamGate.gate(Flux.just(think, fin("好的", null)),
                List.of(phone), 16, new RecordingHandler()).collectList().block();
        assertThat(redacted).allSatisfy(c -> assertThat(c.content()).doesNotContain("13800138000"));
        assertThat(redacted.get(0).type()).isEqualTo(StreamEventType.REASONING_CHUNK);

        // 扣留：思考增量里的关键词同样不下发
        RecordingHandler handler = new RecordingHandler();
        StreamChunk thinking = new StreamChunk(StreamEventType.REASONING_CHUNK, "任务里带着 WITHHOLD 这个词", false);
        List<StreamChunk> suppressed = PolicyStreamGate.gate(Flux.just(thinking, fin("正常回答", null)),
                List.of(suppress), 16, handler).collectList().block();
        assertThat(suppressed).allSatisfy(c -> assertThat(c.content()).doesNotContain("WITHHOLD"));
        assertThat(handler.suppressed).isEmpty();
        assertThat(suppressed.get(suppressed.size() - 1).content()).isEqualTo("正常回答");
    }

    @Test
    void completionWithoutAFinalChunkStillEvaluatesWhatWasBuffered() {
        PolicyRule suppress = rule(1, "扣留", PolicyEffect.SUPPRESS_OUTPUT, PolicyPatternType.KEYWORD, "WITHHOLD");
        RecordingHandler handler = new RecordingHandler();

        List<StreamChunk> out = PolicyStreamGate.gate(Flux.just(text("没有终态分片 WITHHOLD")), List.of(suppress), 16, handler)
                .collectList().block();

        assertThat(out).hasSize(1);
        assertThat(out.get(0).type()).isEqualTo(StreamEventType.FINAL);
        assertThat(out.get(0).content()).startsWith("【扣留】");
        assertThat(handler.suppressed).hasSize(1);
    }

    @Test
    void smallDeltasStayBufferedUntilPastTheHoldbackWindow() {
        PolicyRule redact = rule(1, "脱敏", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.KEYWORD, "alpha");
        List<String> emitted = new ArrayList<>();
        // holdback = max(holdbackChars, keywordLen + 8)；传 4 → 实际 holdback 为 13
        PolicyStreamGate.gate(Flux.just(text("0123456789"), text("abcdefghij"), fin("0123456789abcdefghij", null)),
                List.of(redact), 4, new RecordingHandler()).subscribe(c -> emitted.add(c.content()));

        // 前两段增量共 20 个字符，超过 13 才放行 7 个；终态是完整文本
        assertThat(emitted).containsExactly("0123456", "0123456789abcdefghij");
    }
}
