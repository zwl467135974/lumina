package io.lumina.agent.service.impl;

import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.policy.PolicyContext;
import io.lumina.agent.policy.PolicyEffect;
import io.lumina.agent.policy.PolicyEvaluator;
import io.lumina.agent.policy.PolicyRule;
import io.lumina.agent.policy.PolicyStreamGate;
import io.lumina.agent.service.PolicyEvaluationService;
import io.lumina.agent.service.PolicyRuleService;
import io.lumina.agent.service.PolicyWithheldService;
import io.lumina.common.core.BaseContext;
import io.lumina.framework.audit.event.AuditEvent;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.List;

/**
 * 策略求值实现（D6）
 *
 * <p>规则每次从库里读（按租户 + Agent，按顺序），不做缓存：规则改动立刻生效。
 * 审计走运行时审计事件通道（Spring 事件 → auditExecutor 异步落库），发布失败只记日志、不影响执行。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PolicyEvaluationServiceImpl implements PolicyEvaluationService {

    static final String PLACEHOLDER_PREFIX = "【策略扣留】该回复命中了策略「";
    static final String PLACEHOLDER_MIDDLE = "」，已被扣留等待复核（复核单号：";
    static final String PLACEHOLDER_SUFFIX = "）。";
    static final String INTERRUPT_PREFIX = "【策略中断】输出在命中策略「";
    static final String INTERRUPT_SUFFIX = "」处被中断。";

    private final PolicyRuleService policyRuleService;
    private final PolicyWithheldService policyWithheldService;
    private final ApplicationEventPublisher eventPublisher;

    @Autowired(required = false)
    private MeterRegistry meterRegistry;

    /** 流式回扣缓冲的字符数（正则规则的最长匹配不要超过它） */
    @Value("${lumina.policy.holdback-chars:64}")
    private int holdbackChars = 64;

    @Override
    public String applyInput(Long agentId, String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        List<PolicyRule> rules = inputRules(agentId);
        if (rules.isEmpty()) {
            return text;
        }
        PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateInput(text, rules);
        if (!ev.redacted()) {
            return text;
        }
        auditApply(ev.applied(), new PolicyContext(agentId, null, null, null), "策略脱敏输入");
        return ev.redactedText();
    }

    @Override
    public PolicyOutcome applyOutput(Long agentId, String text, PolicyContext ctx) {
        PolicyContext context = ctx != null ? ctx : PolicyContext.of(agentId, null);
        if (text == null || text.isEmpty()) {
            return new PolicyOutcome(text, false, null, false, false, List.of());
        }
        List<PolicyRule> rules = outputRules(agentId);
        if (rules.isEmpty()) {
            return new PolicyOutcome(text, false, null, false, false, List.of());
        }
        PolicyEvaluator.Evaluation ev = PolicyEvaluator.evaluateOutput(text, rules);
        if (ev.suppressed()) {
            return suppress(ev.suppressRule(), text, context, ev.applied());
        }
        if (ev.interrupted()) {
            auditApply(ev.applied(), context, "策略中断输出（位置 " + ev.interruptAt() + "）");
            return new PolicyOutcome(ev.redactedText() + interruptNotice(ev.interruptRule()), false, null,
                    true, ev.redacted(), ev.applied());
        }
        if (ev.redacted()) {
            auditApply(ev.applied(), context, "策略脱敏输出");
            return new PolicyOutcome(ev.redactedText(), false, null, false, true, ev.applied());
        }
        return new PolicyOutcome(text, false, null, false, false, List.of());
    }

    @Override
    public Flux<StreamChunk> gateStream(Flux<StreamChunk> upstream, Long agentId, PolicyContext ctx) {
        PolicyContext context = ctx != null ? ctx : PolicyContext.of(agentId, null);
        List<PolicyRule> rules = outputRules(agentId);
        if (rules.isEmpty()) {
            return upstream;
        }
        return PolicyStreamGate.gate(upstream, rules, holdbackChars, new PolicyStreamGate.Handler() {
            @Override
            public String onSuppressed(PolicyRule rule, String fullContent) {
                String reviewId = policyWithheldService.record(rule, fullContent, context);
                auditApply(List.of(new PolicyEvaluator.Applied(rule.getId(), rule.getName(),
                        rule.getEffect().name(), 1)), context, "策略扣留输出（复核单号 " + reviewId + "）");
                return placeholder(rule, reviewId);
            }

            @Override
            public String onInterrupted(PolicyRule rule, int matchedAt) {
                auditApply(List.of(new PolicyEvaluator.Applied(rule.getId(), rule.getName(),
                        rule.getEffect().name(), 1)), context, "策略中断输出（位置 " + matchedAt + "）");
                return interruptNotice(rule);
            }

            @Override
            public void onRedacted(List<PolicyEvaluator.Applied> applied) {
                auditApply(applied, context, "策略脱敏输出");
            }
        });
    }

    // ==================== 内部 ====================

    private PolicyOutcome suppress(PolicyRule rule, String fullContent, PolicyContext ctx,
                                   List<PolicyEvaluator.Applied> applied) {
        String reviewId = policyWithheldService.record(rule, fullContent, ctx);
        auditApply(applied, ctx, "策略扣留输出（复核单号 " + reviewId + "）");
        return new PolicyOutcome(placeholder(rule, reviewId), true, reviewId, false, false, applied);
    }

    private List<PolicyRule> inputRules(Long agentId) {
        return policyRuleService.enabledFor(tenantId(), agentId).stream()
                .filter(rule -> rule.getEffect() == PolicyEffect.REDACT_INPUT)
                .toList();
    }

    private List<PolicyRule> outputRules(Long agentId) {
        return policyRuleService.enabledFor(tenantId(), agentId).stream()
                .filter(rule -> rule.getEffect().outputSide())
                .toList();
    }

    static String placeholder(PolicyRule rule, String reviewId) {
        return PLACEHOLDER_PREFIX + rule.getName() + PLACEHOLDER_MIDDLE + reviewId + PLACEHOLDER_SUFFIX;
    }

    static String interruptNotice(PolicyRule rule) {
        return INTERRUPT_PREFIX + rule.getName() + INTERRUPT_SUFFIX;
    }

    private static Long tenantId() {
        return BaseContext.getTenantId() != null ? BaseContext.getTenantId() : 0L;
    }

    /** 运行时审计：只记规则与命中次数（不记原文） */
    private void auditApply(List<PolicyEvaluator.Applied> applied, PolicyContext ctx, String prefix) {
        if (applied == null || applied.isEmpty()) {
            return;
        }
        for (PolicyEvaluator.Applied item : applied) {
            try {
                eventPublisher.publishEvent(AuditEvent.builder()
                        .module("policy")
                        .action("APPLY")
                        .description(prefix + ": " + item.ruleName() + "（命中 " + item.matches() + " 次）")
                        .targetType("policy_rule")
                        .targetId(item.ruleId() != null ? String.valueOf(item.ruleId()) : null)
                        .success(true)
                        .durationMs(0L)
                        .tenantId(tenantId())
                        .userId(ctx.userId() != null ? ctx.userId() : BaseContext.getUserId())
                        .agentId(ctx.agentId())
                        .traceUuid(ctx.traceUuid() != null ? ctx.traceUuid() : BaseContext.getTraceUuid())
                        .conversationUuid(ctx.conversationUuid())
                        .build());
            } catch (RuntimeException e) {
                log.warn("策略审计发布失败（不影响执行）: {}", e.getMessage());
            }
            if (meterRegistry != null) {
                try {
                    meterRegistry.counter("agent.policy.actions", "effect", item.effect(), "rule", item.ruleName())
                            .increment();
                } catch (RuntimeException ignored) {
                    // 指标失败不影响执行
                }
            }
        }
    }
}
