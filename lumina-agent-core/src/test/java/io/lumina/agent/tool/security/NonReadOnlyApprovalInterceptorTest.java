package io.lumina.agent.tool.security;

import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 非只读确认拦截器（B1 批次 4 默认策略）单元测试
 *
 * <p>五条规则逐一验证，外加：只产出 ASK 不产出 DENY、判定故障按非只读处理、
 * 排在会话模式拦截器之后、出厂默认值。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class NonReadOnlyApprovalInterceptorTest {

    private LuminaAgentProperties properties;
    private NonReadOnlyApprovalInterceptor interceptor;

    @BeforeEach
    void setUp() {
        properties = new LuminaAgentProperties();
        // 默认名单为空（只读性在工具源头声明）；本测试用名单把 util.search 标为只读
        properties.getTool().getSecurity().setReadonlyTools(List.of("util.search"));
        interceptor = new NonReadOnlyApprovalInterceptor(properties, new DefaultReadOnlyToolClassifier(properties));
    }

    @AfterEach
    void tearDown() {
        BaseContext.clearSessionMode();
    }

    private ToolExecutionContext ctx(String tool) {
        return new ToolExecutionContext(tool, "test", "{}", "conv-1", 1L, 10L);
    }

    @Test
    void factoryDefaultsEnableAskingForInteractiveCallsOnly() {
        LuminaAgentProperties.SecurityConfig defaults = new LuminaAgentProperties.SecurityConfig();

        assertThat(defaults.isEnabled()).isTrue();
        assertThat(defaults.isAskNonReadOnly()).isTrue();
        assertThat(defaults.isReadonlyAutoApprove()).isTrue();
        assertThat(defaults.isExternalAskNonReadOnly()).isFalse();
    }

    // ==================== 五条规则 ====================

    @Test
    void rule1DisabledSwitchAbstainsEvenForNonReadOnlyInBuild() {
        properties.getTool().getSecurity().setAskNonReadOnly(false);
        BaseContext.setSessionMode("BUILD");

        assertThat(interceptor.beforeExecute(ctx("util.http")).type()).isEqualTo(ToolDecision.Type.CONTINUE);
    }

    @Test
    void rule2UnsetModeAbstainsByDefaultBecauseNobodyIsPresentToConfirm() {
        BaseContext.clearSessionMode();

        assertThat(interceptor.beforeExecute(ctx("util.http")).type()).isEqualTo(ToolDecision.Type.CONTINUE);
    }

    @Test
    void rule2UnsetModeAsksWhenExternalSwitchIsOn() {
        properties.getTool().getSecurity().setExternalAskNonReadOnly(true);
        BaseContext.clearSessionMode();

        assertThat(interceptor.beforeExecute(ctx("util.http")).type()).isEqualTo(ToolDecision.Type.ASK);
        assertThat(interceptor.beforeExecute(ctx("util.search")).type()).isEqualTo(ToolDecision.Type.CONTINUE);
    }

    @Test
    void rule3PlanAbstainsBecauseSessionModeInterceptorAlreadyDenied() {
        BaseContext.setSessionMode("PLAN");

        assertThat(interceptor.beforeExecute(ctx("util.http")).type()).isEqualTo(ToolDecision.Type.CONTINUE);
    }

    @Test
    void rule4ProvablyReadOnlyAbstains() {
        BaseContext.setSessionMode("BUILD");
        ToolExecutionContext hinted = new ToolExecutionContext("mcp__x__read", "mcp", "{}", "c", 1L, 1L, true);
        ToolExecutionContext safeCode = new ToolExecutionContext("code.execute", "code",
                "{\"language\":\"python\",\"code\":\"print(1)\"}", "c", 1L, 1L, null);

        assertThat(interceptor.beforeExecute(ctx("util.search")).type()).isEqualTo(ToolDecision.Type.CONTINUE);
        assertThat(interceptor.beforeExecute(hinted).type()).isEqualTo(ToolDecision.Type.CONTINUE);
        assertThat(interceptor.beforeExecute(safeCode).type()).isEqualTo(ToolDecision.Type.CONTINUE);
    }

    @Test
    void rule5EverythingElseAsksWithAUserFacingReason() {
        BaseContext.setSessionMode("BUILD");
        ToolExecutionContext unsafeCode = new ToolExecutionContext("code.execute", "code",
                "{\"language\":\"python\",\"code\":\"open('/tmp/x','w')\"}", "c", 1L, 1L, null);

        ToolDecision decision = interceptor.beforeExecute(ctx("util.httpRequest"));
        assertThat(decision.type()).isEqualTo(ToolDecision.Type.ASK);
        assertThat(decision.reason()).isEqualTo(NonReadOnlyApprovalInterceptor.ASK_REASON);
        assertThat(decision.reason()).doesNotContain("POST");
        assertThat(interceptor.beforeExecute(unsafeCode).type()).isEqualTo(ToolDecision.Type.ASK);
    }

    // ==================== 边界 ====================

    @Test
    void yoloStillAsksHereSoThePipelineDecidesWhoMaySkipApproval() {
        BaseContext.setSessionMode("YOLO");

        assertThat(interceptor.beforeExecute(ctx("util.http")).type()).isEqualTo(ToolDecision.Type.ASK);
    }

    @Test
    void neverDenies() {
        for (String mode : new String[]{null, "PLAN", "BUILD", "YOLO", "bUiLd"}) {
            BaseContext.setSessionMode(mode);
            assertThat(interceptor.beforeExecute(ctx("util.http")).type()).isNotEqualTo(ToolDecision.Type.DENY);
        }
    }

    @Test
    void unsetModeAbstainsBeforeTouchingTheClassifier() {
        NonReadOnlyApprovalInterceptor spy = new NonReadOnlyApprovalInterceptor(properties, context -> {
            throw new AssertionError("非交互入口不应做只读判定");
        });
        BaseContext.clearSessionMode();

        assertThat(spy.beforeExecute(ctx("util.http")).type()).isEqualTo(ToolDecision.Type.CONTINUE);
    }

    @Test
    void classifierExceptionFailsClosedToAsk() {
        NonReadOnlyApprovalInterceptor failing = new NonReadOnlyApprovalInterceptor(properties, context -> {
            throw new IllegalStateException("分类器故障");
        });
        BaseContext.setSessionMode("BUILD");

        assertThat(failing.beforeExecute(ctx("util.search")).type()).isEqualTo(ToolDecision.Type.ASK);
    }

    @Test
    void missingClassifierFailsClosedToAsk() {
        NonReadOnlyApprovalInterceptor bare = new NonReadOnlyApprovalInterceptor(properties, null);
        BaseContext.setSessionMode("BUILD");

        assertThat(bare.beforeExecute(ctx("util.search")).type()).isEqualTo(ToolDecision.Type.ASK);
    }

    @Test
    void runsAfterSessionModeInterceptor() {
        int sessionModeOrder = new SessionModeInterceptor(new DefaultReadOnlyToolClassifier(properties)).getOrder();

        assertThat(interceptor.getOrder()).isGreaterThan(sessionModeOrder);
        assertThat(interceptor.getOrder()).isLessThan(Ordered.LOWEST_PRECEDENCE);
    }
}
