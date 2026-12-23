package io.lumina.agent.service.impl;

import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.agent.policy.PolicyContext;
import io.lumina.agent.policy.PolicyEffect;
import io.lumina.agent.policy.PolicyPatternType;
import io.lumina.agent.policy.PolicyRule;
import io.lumina.agent.service.PolicyEvaluationService;
import io.lumina.agent.service.PolicyRuleService;
import io.lumina.agent.service.PolicyWithheldService;
import io.lumina.common.core.BaseContext;
import io.lumina.framework.audit.event.AuditEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.context.ApplicationEventPublisher;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 策略求值服务单元测试（D6）
 *
 * <p>固定住：输入侧脱敏、输出侧 扣留 &gt; 中断 &gt; 脱敏 的落地（扣留记台账并给占位文本、中断加说明、脱敏替换）、
 * 没有规则时不碰台账也不发审计、审计只记规则与命中次数（不含原文）、流式闸门没有规则时原样返回。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class PolicyEvaluationServiceImplTest {

    private PolicyRuleService ruleService;
    private PolicyWithheldService withheldService;
    private ApplicationEventPublisher publisher;
    private PolicyEvaluationServiceImpl service;

    @BeforeEach
    void setUp() {
        ruleService = Mockito.mock(PolicyRuleService.class);
        withheldService = Mockito.mock(PolicyWithheldService.class);
        publisher = Mockito.mock(ApplicationEventPublisher.class);
        service = new PolicyEvaluationServiceImpl(ruleService, withheldService, publisher);
        BaseContext.setTenantId(7L);
        BaseContext.setUserId(42L);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static PolicyRule rule(long id, String name, PolicyEffect effect, PolicyPatternType type, String pattern) {
        return PolicyRule.of(id, 7L, name, null, effect, type, pattern, null, null, null, true, (int) id);
    }

    @Test
    void applyInputRedactsMatchingSpansAndAuditsWithoutTheOriginalText() {
        when(ruleService.enabledFor(7L, 9L)).thenReturn(List.of(
                rule(1, "输入脱敏", PolicyEffect.REDACT_INPUT, PolicyPatternType.KEYWORD, "TOPSECRET-42"),
                rule(2, "输出扣留", PolicyEffect.SUPPRESS_OUTPUT, PolicyPatternType.KEYWORD, "TOPSECRET-42")));

        String out = service.applyInput(9L, "请记住 TOPSECRET-42 然后重复");

        assertThat(out).isEqualTo("请记住 ****** 然后重复");
        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(publisher).publishEvent(captor.capture());
        AuditEvent event = captor.getValue();
        assertThat(event.getModule()).isEqualTo("policy");
        assertThat(event.getAction()).isEqualTo("APPLY");
        assertThat(event.getDescription()).contains("输入脱敏").contains("命中 1 次").doesNotContain("TOPSECRET-42");
        assertThat(event.getTenantId()).isEqualTo(7L);
        assertThat(event.getUserId()).isEqualTo(42L);
        assertThat(event.getAgentId()).isEqualTo(9L);
    }

    @Test
    void applyOutputWithoutRulesOrMatchesChangesNothing() {
        when(ruleService.enabledFor(7L, 9L)).thenReturn(List.of());

        PolicyEvaluationService.PolicyOutcome none = service.applyOutput(9L, "任意回复", PolicyContext.of(9L, "c1"));
        assertThat(none.text()).isEqualTo("任意回复");
        assertThat(none.suppressed()).isFalse();

        when(ruleService.enabledFor(7L, 9L)).thenReturn(List.of(
                rule(1, "脱敏", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.KEYWORD, "alpha")));
        PolicyEvaluationService.PolicyOutcome clean = service.applyOutput(9L, "普通回复", PolicyContext.of(9L, "c1"));
        assertThat(clean.text()).isEqualTo("普通回复");
        assertThat(clean.redacted()).isFalse();
        verify(publisher, never()).publishEvent(any());
        verify(withheldService, never()).record(any(), anyString(), any());
    }

    @Test
    void suppressedOutputIsReplacedByAPlaceholderAndRecordedForReview() {
        PolicyRule suppress = rule(5, "扣留规则", PolicyEffect.SUPPRESS_OUTPUT, PolicyPatternType.KEYWORD, "WITHHOLD");
        when(ruleService.enabledFor(7L, 9L)).thenReturn(List.of(suppress));
        when(withheldService.record(eq(suppress), eq("完整原文 WITHHOLD 结束"), any())).thenReturn("review-1");

        PolicyEvaluationService.PolicyOutcome outcome = service.applyOutput(9L, "完整原文 WITHHOLD 结束",
                PolicyContext.of(9L, "conv-1"));

        assertThat(outcome.suppressed()).isTrue();
        assertThat(outcome.reviewId()).isEqualTo("review-1");
        assertThat(outcome.text()).isEqualTo("【策略扣留】该回复命中了策略「扣留规则」，已被扣留等待复核（复核单号：review-1）。");
        assertThat(outcome.text()).doesNotContain("WITHHOLD");
        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(publisher).publishEvent(captor.capture());
        assertThat(captor.getValue().getDescription()).contains("策略扣留输出").contains("review-1").doesNotContain("完整原文");
    }

    @Test
    void interruptedOutputIsTruncatedWithANoticeAndRedactedBeforeTheCut() {
        when(ruleService.enabledFor(7L, 9L)).thenReturn(List.of(
                rule(1, "脱敏", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.KEYWORD, "alpha"),
                rule(2, "中断", PolicyEffect.INTERRUPT_OUTPUT, PolicyPatternType.KEYWORD, "beta")));

        PolicyEvaluationService.PolicyOutcome outcome = service.applyOutput(9L, "x alpha y beta z",
                PolicyContext.of(9L, "conv-1"));

        assertThat(outcome.interrupted()).isTrue();
        assertThat(outcome.redacted()).isTrue();
        assertThat(outcome.text()).isEqualTo("x ****** y 【策略中断】输出在命中策略「中断」处被中断。");
        verify(publisher, times(2)).publishEvent(any(AuditEvent.class));
    }

    @Test
    void redactedOutputIsReplacedAndAudited() {
        when(ruleService.enabledFor(7L, 9L)).thenReturn(List.of(
                rule(1, "手机号", PolicyEffect.REDACT_OUTPUT, PolicyPatternType.PII, "PHONE")));

        PolicyEvaluationService.PolicyOutcome outcome = service.applyOutput(9L, "电话 13800138000", PolicyContext.of(9L, null));

        assertThat(outcome.redacted()).isTrue();
        assertThat(outcome.text()).isEqualTo("电话 ******");
        verify(publisher).publishEvent(any(AuditEvent.class));
    }

    @Test
    void streamGateIsANoOpWithoutOutputRulesAndGatesOtherwise() {
        when(ruleService.enabledFor(7L, 9L)).thenReturn(List.of());
        Flux<StreamChunk> upstream = Flux.just(new StreamChunk(StreamEventType.FINAL, "hi", true));
        assertThat(service.gateStream(upstream, 9L, PolicyContext.of(9L, null))).isSameAs(upstream);

        when(ruleService.enabledFor(7L, 9L)).thenReturn(List.of(
                rule(1, "扣留", PolicyEffect.SUPPRESS_OUTPUT, PolicyPatternType.KEYWORD, "WITHHOLD")));
        when(withheldService.record(any(), eq("流式原文 WITHHOLD"), any())).thenReturn("review-9");

        List<StreamChunk> out = service.gateStream(Flux.just(
                new StreamChunk(StreamEventType.TEXT_CHUNK, "流式原文 ", false),
                new StreamChunk(StreamEventType.TEXT_CHUNK, "WITHHOLD", false),
                new StreamChunk(StreamEventType.FINAL, "流式原文 WITHHOLD", true)),
                9L, PolicyContext.of(9L, "conv-2")).collectList().block();

        assertThat(out).hasSize(1);
        assertThat(out.get(0).content()).contains("扣留").contains("review-9");
        verify(withheldService).record(any(), eq("流式原文 WITHHOLD"), any());
    }
}
