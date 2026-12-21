package io.lumina.agent.tool.security;

import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 出厂默认策略下的整条管线（B1 批次 4）
 *
 * <p>用真实的三个内置拦截器 + 默认只读分类器组装管线，验证设计 4.7 的验收口径：
 * BUILD 的非只读工具转确认；YOLO 不确认；PLAN 只放行只读；会话模式为空的外部入口行为不变；
 * 只读工具免确认；平台 DENY 名单仍先于一切。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class DefaultApprovalPolicyTest {

    private LuminaAgentProperties properties;
    private final List<String> askedTools = new ArrayList<>();
    private boolean nextVerdict = true;

    @BeforeEach
    void setUp() {
        properties = new LuminaAgentProperties();
        properties.getTool().getSecurity().setReadonlyTools(List.of("util.search"));
    }

    @AfterEach
    void tearDown() {
        BaseContext.clearSessionMode();
    }

    private ToolSecurityPipeline pipeline() {
        ReadOnlyToolClassifier classifier = new DefaultReadOnlyToolClassifier(properties);
        List<ToolExecutionInterceptor> interceptors = List.of(
                new ConfigToolInterceptor(properties),
                new SessionModeInterceptor(classifier),
                new NonReadOnlyApprovalInterceptor(properties, classifier));
        ToolApprovalPort port = (context, reason) -> {
            askedTools.add(context.getToolName());
            return nextVerdict;
        };
        return new ToolSecurityPipeline(interceptors, List.of(), port, classifier);
    }

    private ToolExecutionContext ctx(String tool) {
        return new ToolExecutionContext(tool, "test", "{}", "conv-1", 1L, 10L);
    }

    private static final String WRITE_TOOL = "util.httpRequest";
    private static final String READ_TOOL = "util.search";

    @Test
    void buildAsksOnceForNonReadOnlyAndRunsWhenApproved() {
        BaseContext.setSessionMode("BUILD");

        assertThat(pipeline().check(ctx(WRITE_TOOL))).isNull();
        assertThat(askedTools).containsExactly(WRITE_TOOL);
    }

    @Test
    void buildFailsClosedWhenTheHumanRejects() {
        BaseContext.setSessionMode("BUILD");
        nextVerdict = false;

        assertThat(pipeline().check(ctx(WRITE_TOOL))).contains("未获批准").contains("需要确认");
        assertThat(askedTools).containsExactly(WRITE_TOOL);
    }

    @Test
    void buildFailsClosedWhenNoApprovalPortIsConfigured() {
        BaseContext.setSessionMode("BUILD");
        ReadOnlyToolClassifier classifier = new DefaultReadOnlyToolClassifier(properties);
        ToolSecurityPipeline pipeline = new ToolSecurityPipeline(
                List.of(new NonReadOnlyApprovalInterceptor(properties, classifier)), List.of(), null, classifier);

        assertThat(pipeline.check(ctx(WRITE_TOOL))).contains("未获批准");
    }

    @Test
    void buildLetsReadOnlyToolsThroughWithoutAsking() {
        BaseContext.setSessionMode("BUILD");

        assertThat(pipeline().check(ctx(READ_TOOL))).isNull();
        assertThat(askedTools).isEmpty();
    }

    @Test
    void yoloSkipsTheHumanButStillHonoursThePlatformDenyList() {
        BaseContext.setSessionMode("YOLO");

        assertThat(pipeline().check(ctx(WRITE_TOOL))).isNull();
        assertThat(askedTools).isEmpty();

        properties.getTool().getSecurity().setDenyTools(List.of(WRITE_TOOL));
        assertThat(pipeline().check(ctx(WRITE_TOOL))).contains("平台策略禁用");
        assertThat(askedTools).isEmpty();
    }

    @Test
    void planOnlyLetsReadOnlyToolsThroughAndNeverAsks() {
        BaseContext.setSessionMode("PLAN");

        assertThat(pipeline().check(ctx(WRITE_TOOL))).contains("PLAN");
        assertThat(pipeline().check(ctx(READ_TOOL))).isNull();
        assertThat(askedTools).isEmpty();
    }

    @Test
    void externalEntryWithoutSessionModeIsUnchangedByDefault() {
        BaseContext.clearSessionMode();

        assertThat(pipeline().check(ctx(WRITE_TOOL))).isNull();
        assertThat(askedTools).isEmpty();
    }

    @Test
    void externalEntryCanOptIntoAsking() {
        BaseContext.clearSessionMode();
        properties.getTool().getSecurity().setExternalAskNonReadOnly(true);

        assertThat(pipeline().check(ctx(WRITE_TOOL))).isNull();
        assertThat(askedTools).containsExactly(WRITE_TOOL);
        assertThat(pipeline().check(ctx(READ_TOOL))).isNull();
    }

    @Test
    void explicitApprovalListStillAppliesToExternalEntries() {
        BaseContext.clearSessionMode();
        properties.getTool().getSecurity().setApprovalTools(List.of(WRITE_TOOL));

        assertThat(pipeline().check(ctx(WRITE_TOOL))).isNull();
        assertThat(askedTools).containsExactly(WRITE_TOOL);
    }

    @Test
    void readOnlyToolsListedForApprovalAreExemptByDefault() {
        BaseContext.setSessionMode("BUILD");
        properties.getTool().getSecurity().setApprovalTools(List.of(READ_TOOL));

        assertThat(pipeline().check(ctx(READ_TOOL))).isNull();
        assertThat(askedTools).isEmpty();
    }

    @Test
    void turningOffReadOnlyAutoApproveMakesListedReadOnlyToolsAsk() {
        BaseContext.setSessionMode("BUILD");
        properties.getTool().getSecurity().setApprovalTools(List.of(READ_TOOL));
        properties.getTool().getSecurity().setReadonlyAutoApprove(false);

        assertThat(pipeline().check(ctx(READ_TOOL))).isNull();
        assertThat(askedTools).containsExactly(READ_TOOL);
    }

    @Test
    void rollbackSwitchRestoresNameListOnlyPolicy() {
        // 回退配置：ask-non-readonly=false → BUILD 下非只读工具不再默认确认，只剩名单策略
        BaseContext.setSessionMode("BUILD");
        properties.getTool().getSecurity().setAskNonReadOnly(false);

        assertThat(pipeline().check(ctx(WRITE_TOOL))).isNull();
        assertThat(askedTools).isEmpty();

        properties.getTool().getSecurity().setApprovalTools(List.of(WRITE_TOOL));
        assertThat(pipeline().check(ctx(WRITE_TOOL))).isNull();
        assertThat(askedTools).containsExactly(WRITE_TOOL);
    }

    @Test
    void guardsStillVetoAfterTheHumanApproves() {
        BaseContext.setSessionMode("BUILD");
        ReadOnlyToolClassifier classifier = new DefaultReadOnlyToolClassifier(properties);
        ToolSecurityPipeline pipeline = new ToolSecurityPipeline(
                List.of(new NonReadOnlyApprovalInterceptor(properties, classifier)),
                List.of(context -> "租户黑名单"), (context, reason) -> true, classifier);

        assertThat(pipeline.check(ctx(WRITE_TOOL))).isEqualTo("租户黑名单");
    }
}
