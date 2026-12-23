package io.lumina.agent.policy;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 策略求值单元测试（D6）
 *
 * <p>固定住四种效果的确定性语义：关键字不区分大小写、正则按写法、PII 实体；输出侧优先级 扣留 &gt; 中断 &gt; 脱敏；
 * 中断在最早的命中处截断、截断前仍脱敏；输入侧只认 REDACT_INPUT。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class PolicyEvaluatorTest {

    private static PolicyRule rule(long id, String name, PolicyEffect effect, PolicyPatternType type, String pattern) {
        return PolicyRule.of(id, 1L, name, null, effect, type, pattern, null, null, null, true, (int) id);
    }

    private static PolicyRule rule(long id, String name, PolicyEffect effect, PolicyPatternType type, String pattern,
                                   String replacement) {
        return PolicyRule.of(id, 1L, name, null, effect, type, pattern, replacement, null, null, true, (int) id);
    }

    @Test
    void keywordRedactionIsCaseInsensitiveAndUsesTheDefaultMask() {
        PolicyRule r = rule(1, "内部代号", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.KEYWORD, "Project-X");

        PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateOutput("关于 project-x 的进展", List.of(r));

        assertThat(ev.redacted()).isTrue();
        assertThat(ev.redactedText()).isEqualTo("关于 ****** 的进展");
        assertThat(ev.applied()).hasSize(1);
        assertThat(ev.applied().get(0).ruleName()).isEqualTo("内部代号");
        assertThat(ev.applied().get(0).matches()).isEqualTo(1);
    }

    @Test
    void customReplacementIsUsedAndPiiEntitiesMatch() {
        PolicyRule phone = rule(1, "手机号", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.PII, "PHONE", "[手机号]");
        PolicyRule email = rule(2, "邮箱", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.PII, "EMAIL");

        PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateOutput(
                "联系 13800138000 或 a@b.com", List.of(phone, email));

        assertThat(ev.redactedText()).isEqualTo("联系 [手机号] 或 ******");
        assertThat(ev.applied()).extracting(PolicyEvaluator.Applied::ruleName).containsExactly("手机号", "邮箱");
    }

    @Test
    void regexRulesCompileAndReplace() {
        PolicyRule code = rule(1, "编号", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.REGEX, "[A-Z]{2}\\d{4}");

        PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateOutput("单号 AB1234，复核 CD5678", List.of(code));

        assertThat(ev.redactedText()).isEqualTo("单号 ******，复核 ******");
        assertThat(ev.applied().get(0).matches()).isEqualTo(2);
    }

    @Test
    void suppressionWinsOverInterruptAndRedaction() {
        PolicyRule redact = rule(1, "脱敏", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.KEYWORD, "alpha");
        PolicyRule interrupt = rule(2, "中断", PolicyEffect.INTERRUPT_OUTPUT, PolicyPatternType.KEYWORD, "beta");
        PolicyRule suppress = rule(3, "扣留", PolicyEffect.SUPPRESS_OUTPUT, PolicyPatternType.KEYWORD, "gamma");

        PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateOutput("alpha beta gamma", List.of(redact, interrupt, suppress));

        assertThat(ev.suppressed()).isTrue();
        assertThat(ev.suppressRule().getName()).isEqualTo("扣留");
        assertThat(ev.interrupted()).isFalse();
        assertThat(ev.redacted()).isFalse();
        assertThat(ev.redactedText()).isEqualTo("alpha beta gamma");
    }

    @Test
    void interruptTruncatesAtTheEarliestMatchAndStillRedactsTheKeptPrefix() {
        PolicyRule redact = rule(1, "脱敏", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.KEYWORD, "alpha");
        PolicyRule interrupt = rule(2, "中断", PolicyEffect.INTERRUPT_OUTPUT, PolicyPatternType.KEYWORD, "beta");

        PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateOutput("x alpha y beta z", List.of(redact, interrupt));

        assertThat(ev.interrupted()).isTrue();
        assertThat(ev.interruptAt()).isEqualTo(10);
        assertThat(ev.redactedText()).isEqualTo("x ****** y ");
        assertThat(ev.redacted()).isTrue();
        assertThat(ev.applied()).extracting(PolicyEvaluator.Applied::effect)
                .containsExactly("INTERRUPT_OUTPUT", "REDACT_OUTPUT");
    }

    @Test
    void twoInterruptRulesPickTheEarliestMatch() {
        PolicyRule late = rule(1, "后", PolicyEffect.INTERRUPT_OUTPUT, PolicyPatternType.KEYWORD, "zeta");
        PolicyRule early = rule(2, "前", PolicyEffect.INTERRUPT_OUTPUT, PolicyPatternType.KEYWORD, "eta");

        PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateOutput("eta and zeta", List.of(late, early));

        assertThat(ev.interruptAt()).isZero();
        assertThat(ev.interruptRule().getName()).isEqualTo("前");
    }

    @Test
    void inputRulesOnlyRedactInputAndLeaveOutputRulesAlone() {
        PolicyRule input = rule(1, "输入脱敏", PolicyEffect.REDACT_INPUT, PolicyPatternType.KEYWORD, "TOPSECRET");
        PolicyRule output = rule(2, "输出扣留", PolicyEffect.SUPPRESS_OUTPUT, PolicyPatternType.KEYWORD, "TOPSECRET");

        PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateInput("记住 TOPSECRET 这个词", List.of(input, output));

        assertThat(ev.redacted()).isTrue();
        assertThat(ev.redactedText()).isEqualTo("记住 ****** 这个词");
        assertThat(ev.suppressed()).isFalse();
        assertThat(ev.interrupted()).isFalse();
    }

    @Test
    void noMatchLeavesTheTextUntouched() {
        PolicyRule r = rule(1, "内部代号", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.KEYWORD, "Project-X");

        PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateOutput("普通回复", List.of(r));

        assertThat(ev.matched()).isFalse();
        assertThat(ev.redactedText()).isEqualTo("普通回复");
        assertThat(ev.applied()).isEmpty();
    }

    @Test
    void emptyRulesOrTextAreNoOps() {
        assertThat(PolicyEvaluator.evaluateOutput("任意", List.of()).matched()).isFalse();
        assertThat(PolicyEvaluator.evaluateInput("任意", null).matched()).isFalse();
        assertThat(PolicyEvaluator.evaluateOutput("", List.of(
                rule(1, "r", PolicyEffect.SUPPRESS_OUTPUT, PolicyPatternType.KEYWORD, "x"))).suppressed()).isFalse();
    }

    @Test
    void invalidRulesAreRejectedAtConstruction() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> PolicyRule.of(null, null, "坏正则",
                        null, PolicyEffect.REDACT_OUTPUT, PolicyPatternType.REGEX, "([", null, null, null, true, 0))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("无法编译");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> PolicyRule.of(null, null, "坏实体",
                        null, PolicyEffect.REDACT_OUTPUT, PolicyPatternType.PII, "NO_SUCH", null, null, null, true, 0))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("不支持的 PII");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> PolicyRule.of(null, null, " ",
                        null, PolicyEffect.REDACT_OUTPUT, PolicyPatternType.KEYWORD, "x", null, null, null, true, 0))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("名称");
    }
}
