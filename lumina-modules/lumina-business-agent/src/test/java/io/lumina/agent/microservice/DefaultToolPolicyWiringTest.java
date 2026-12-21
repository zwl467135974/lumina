package io.lumina.agent.microservice;

import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.service.impl.NotificationToolApprovalPort;
import io.lumina.agent.tool.security.ReadOnlyToolClassifier;
import io.lumina.agent.tool.security.ToolApprovalPort;
import io.lumina.agent.tool.security.ToolExecutionContext;
import io.lumina.agent.tool.security.ToolExecutionInterceptor;
import io.lumina.agent.tool.security.ToolSecurityPipeline;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 出厂默认策略在真实 Spring 上下文里的装配（B1 批次 4）
 *
 * <p>单测用手搭的管线验证规则；这里验证的是"发出去的东西"：默认值绑定成什么、
 * 拦截器 Bean 是否都被收进管线且顺序正确、审批端口是否是通知审批、
 * 以及用上下文里的真实拦截器组装时五条规则是否成立。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@SpringBootTest(classes = AgentServiceOnlyApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = "lumina.security.gateway.token=microservice-trust-token-0123456789abcdef0123456789abcdef")
@ActiveProfiles("test")
class DefaultToolPolicyWiringTest {

    private static final String WRITE_TOOL = "util.httpRequest";

    @Autowired
    private ToolSecurityPipeline pipeline;

    @Autowired
    private List<ToolExecutionInterceptor> interceptors;

    @Autowired
    private ReadOnlyToolClassifier classifier;

    @Autowired
    private ToolApprovalPort approvalPort;

    @Autowired
    private LuminaAgentProperties properties;

    @AfterEach
    void tearDown() {
        BaseContext.clearSessionMode();
    }

    private static ToolExecutionContext ctx(String tool, Boolean readOnlyHint) {
        return new ToolExecutionContext(tool, "test", "{}", "conv-1", 1L, 10L, readOnlyHint);
    }

    @Test
    void factoryDefaultsAreWhatShips() {
        LuminaAgentProperties.SecurityConfig security = properties.getTool().getSecurity();

        assertThat(security.isEnabled()).isTrue();
        assertThat(security.isAskNonReadOnly()).isTrue();
        assertThat(security.isReadonlyAutoApprove()).isTrue();
        assertThat(security.isExternalAskNonReadOnly()).isFalse();
        assertThat(security.getApprovalTimeoutSeconds()).isEqualTo(120);
        assertThat(security.getDenyTools()).isEmpty();
        assertThat(security.getApprovalTools()).isEmpty();
    }

    @Test
    void everyPolicyInterceptorIsCollectedInDocumentedOrder() {
        List<String> order = interceptors.stream()
                .sorted(Comparator.comparingInt(ToolExecutionInterceptor::getOrder))
                .map(interceptor -> interceptor.getClass().getSimpleName())
                .toList();

        assertThat(order).containsExactly("ConfigToolInterceptor", "SessionModeInterceptor", "NonReadOnlyApprovalInterceptor");
    }

    @Test
    void approvalIsDeliveredByTheNotificationChannel() {
        assertThat(approvalPort).isInstanceOf(NotificationToolApprovalPort.class);
    }

    @Test
    void shippedInterceptorsAskOnceInBuildAndRunReadOnlyToolsWithoutAsking() {
        List<String> asked = new ArrayList<>();
        ToolSecurityPipeline effective = new ToolSecurityPipeline(interceptors, List.of(), (context, reason) -> {
            asked.add(context.getToolName());
            return true;
        }, classifier);
        BaseContext.setSessionMode("BUILD");

        assertThat(effective.check(ctx(WRITE_TOOL, null))).isNull();
        assertThat(asked).containsExactly(WRITE_TOOL);

        assertThat(effective.check(ctx("mcp__x__read", true))).isNull();
        assertThat(asked).hasSize(1);
    }

    @Test
    void shippedInterceptorsKeepYoloPlanAndExternalEntriesAsDocumented() {
        List<String> asked = new ArrayList<>();
        ToolSecurityPipeline effective = new ToolSecurityPipeline(interceptors, List.of(), (context, reason) -> {
            asked.add(context.getToolName());
            return false;
        }, classifier);

        BaseContext.setSessionMode("YOLO");
        assertThat(effective.check(ctx(WRITE_TOOL, null))).isNull();

        BaseContext.setSessionMode("PLAN");
        assertThat(effective.check(ctx(WRITE_TOOL, null))).contains("PLAN");
        assertThat(effective.check(ctx("mcp__x__read", true))).isNull();

        BaseContext.clearSessionMode();
        assertThat(effective.check(ctx(WRITE_TOOL, null))).isNull();

        assertThat(asked).isEmpty();
    }

    @Test
    void theContextPipelineBeanItselfIsUsable() {
        // 真实审批端口会写 Redis 并等待决定，这里只走只读路径验证管线 Bean 本身可用。
        // 非只读路径由上面的用例用上下文里的同一组拦截器验证
        BaseContext.setSessionMode("BUILD");

        assertThat(pipeline.check(ctx("mcp__x__read", true))).isNull();
    }
}
