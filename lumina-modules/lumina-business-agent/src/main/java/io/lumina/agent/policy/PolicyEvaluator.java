package io.lumina.agent.policy;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;

/**
 * 策略求值（D6，纯函数）：把一组已编译的规则作用到一段文本上，给出确定性结果
 *
 * <p>输出侧的优先级：扣留 &gt; 中断 &gt; 脱敏——
 * <ul>
 *   <li>任一 {@code SUPPRESS_OUTPUT} 规则命中 → 扣留整段（不再算中断与脱敏）</li>
 *   <li>否则任一 {@code INTERRUPT_OUTPUT} 规则命中 → 在最早的命中处截断，截断前的部分仍按脱敏规则处理</li>
 *   <li>否则按顺序应用 {@code REDACT_OUTPUT} 规则</li>
 * </ul>
 * 输入侧只有 {@code REDACT_INPUT}（脱敏后交给模型）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class PolicyEvaluator {

    /** 一条规则实际命中了几次（记审计 / 指标用，不含原文） */
    public record Applied(Long ruleId, String ruleName, String effect, int matches) {
    }

    /**
     * @param suppressed    是否扣留整段
     * @param suppressRule  命中的扣留规则
     * @param interrupted   是否中断
     * @param interruptAt   中断位置（原文下标，之前的部分保留）
     * @param interruptRule 命中的中断规则
     * @param redactedText  脱敏（并按中断位置截断）后的文本；没有任何脱敏命中时与原文相同
     * @param redacted      是否有脱敏命中
     * @param applied       每条规则命中的次数
     */
    public record Evaluation(boolean suppressed, PolicyRule suppressRule,
                             boolean interrupted, int interruptAt, PolicyRule interruptRule,
                             String redactedText, boolean redacted, List<Applied> applied) {

        public boolean matched() {
            return suppressed || interrupted || redacted;
        }

        static Evaluation none(String text) {
            return new Evaluation(false, null, false, -1, null, text, false, List.of());
        }
    }

    private PolicyEvaluator() {
    }

    /**
     * 输入侧求值：只应用 {@code REDACT_INPUT} 规则
     */
    public static Evaluation evaluateInput(String text, List<PolicyRule> inputRules) {
        String source = text == null ? "" : text;
        if (inputRules == null || inputRules.isEmpty() || source.isEmpty()) {
            return Evaluation.none(source);
        }
        List<Applied> applied = new ArrayList<>();
        String current = source;
        for (PolicyRule rule : inputRules) {
            if (rule.getEffect() != PolicyEffect.REDACT_INPUT) {
                continue;
            }
            int count = countMatches(rule, current);
            if (count > 0) {
                current = replaceAll(rule, current);
                applied.add(new Applied(rule.getId(), rule.getName(), rule.getEffect().name(), count));
            }
        }
        return new Evaluation(false, null, false, -1, null, current, !applied.isEmpty(), List.copyOf(applied));
    }

    /**
     * 输出侧求值：扣留 &gt; 中断 &gt; 脱敏
     */
    public static Evaluation evaluateOutput(String text, List<PolicyRule> outputRules) {
        String source = text == null ? "" : text;
        if (outputRules == null || outputRules.isEmpty() || source.isEmpty()) {
            return Evaluation.none(source);
        }
        // 1. 扣留：任一扣留规则命中就整段扣留
        for (PolicyRule rule : outputRules) {
            if (rule.getEffect() == PolicyEffect.SUPPRESS_OUTPUT && firstMatch(rule, source) >= 0) {
                int count = countMatches(rule, source);
                return new Evaluation(true, rule, false, -1, null, source, false,
                        List.of(new Applied(rule.getId(), rule.getName(), rule.getEffect().name(), count)));
            }
        }
        // 2. 中断：取最早的命中位置
        int interruptAt = -1;
        PolicyRule interruptRule = null;
        for (PolicyRule rule : outputRules) {
            if (rule.getEffect() != PolicyEffect.INTERRUPT_OUTPUT) {
                continue;
            }
            int at = firstMatch(rule, source);
            if (at >= 0 && (interruptAt < 0 || at < interruptAt)) {
                interruptAt = at;
                interruptRule = rule;
            }
        }
        // 3. 脱敏：中断时只处理截断前的部分
        String scope = interruptAt >= 0 ? source.substring(0, interruptAt) : source;
        List<Applied> applied = new ArrayList<>();
        String current = scope;
        boolean redactedAny = false;
        for (PolicyRule rule : outputRules) {
            if (rule.getEffect() != PolicyEffect.REDACT_OUTPUT) {
                continue;
            }
            int count = countMatches(rule, current);
            if (count > 0) {
                current = replaceAll(rule, current);
                redactedAny = true;
                applied.add(new Applied(rule.getId(), rule.getName(), rule.getEffect().name(), count));
            }
        }
        if (interruptRule != null) {
            int interruptCount = countMatches(interruptRule, source);
            applied.add(0, new Applied(interruptRule.getId(), interruptRule.getName(),
                    interruptRule.getEffect().name(), interruptCount));
        }
        return new Evaluation(false, null, interruptAt >= 0, interruptAt, interruptRule,
                current, redactedAny, List.copyOf(applied));
    }

    private static int firstMatch(PolicyRule rule, String text) {
        Matcher matcher = rule.compiled().matcher(text);
        return matcher.find() ? matcher.start() : -1;
    }

    private static int countMatches(PolicyRule rule, String text) {
        Matcher matcher = rule.compiled().matcher(text);
        int count = 0;
        while (matcher.find()) {
            count++;
            if (matcher.end() == matcher.start()) {
                break; // 零宽匹配保护
            }
        }
        return count;
    }

    private static String replaceAll(PolicyRule rule, String text) {
        Matcher matcher = rule.compiled().matcher(text);
        return matcher.replaceAll(Matcher.quoteReplacement(rule.replacementText()));
    }
}
