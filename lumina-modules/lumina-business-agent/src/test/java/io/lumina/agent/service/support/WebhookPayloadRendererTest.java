package io.lumina.agent.service.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * WebhookPayloadRenderer 单元测试
 *
 * <p>固定住占位符语义与"只替换、不执行"的边界：路径取不到给空串、非 JSON 报文只有 {@code {{payload}}} 可用、
 * 含正则特殊字符的报文原样输出。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class WebhookPayloadRendererTest {

    private static final String JSON = "{\"event\":\"deploy\",\"ok\":true,\"items\":[{\"id\":7},{\"id\":8}],"
            + "\"nested\":{\"deep\":{\"value\":\"x\"}}}";

    private static final Instant RECEIVED = Instant.parse("2026-12-22T10:00:00Z");

    private final WebhookPayloadRenderer renderer = new WebhookPayloadRenderer(new ObjectMapper());

    private String render(String template, String payload, Map<String, String> headers) {
        return renderer.render(template, payload, headers, RECEIVED);
    }

    @Test
    void payloadAndHeaderAndTimestampPlaceholdersAreReplaced() {
        String rendered = render("事件：{{header.X-Event}} / {{ payload }} / 于 {{timestamp}}",
                JSON, Map.of("x-event", "deploy.finished"));

        assertThat(rendered).isEqualTo("事件：deploy.finished / " + JSON + " / 于 " + RECEIVED);
    }

    @Test
    void jsonPathsResolveNestedFieldsAndArrayIndexes() {
        assertThat(render("{{payload.event}}={{payload.ok}} #{{payload.items[1].id}} {{payload.nested.deep.value}}",
                JSON, Map.of())).isEqualTo("deploy=true #8 x");
        // 对象 / 数组值以紧凑 JSON 输出
        assertThat(render("{{payload.items[0]}}", JSON, Map.of())).isEqualTo("{\"id\":7}");
    }

    @Test
    void missingPathsAndHeadersRenderAsEmpty() {
        assertThat(render("[{{payload.missing}}][{{payload.items[9].id}}][{{payload.nested.nope.deep}}]",
                JSON, Map.of())).isEqualTo("[][][]");
        assertThat(render("[{{header.X-Not-Sent}}]", JSON, Map.of())).isEqualTo("[]");
    }

    @Test
    void nonJsonPayloadOnlySupportsTheWholePayloadPlaceholder() {
        String form = "repo=lumina&branch=master&status=$ok$";

        assertThat(render("收到：{{payload}}", form, Map.of())).isEqualTo("收到：" + form);
        assertThat(render("分支 {{payload.branch}}", form, Map.of())).isEqualTo("分支 ");
    }

    @Test
    void blankTemplateReturnsThePayloadAsIs() {
        assertThat(renderer.render(null, JSON, Map.of(), RECEIVED)).isEqualTo(JSON);
        assertThat(renderer.render("   ", JSON, Map.of(), RECEIVED)).isEqualTo(JSON);
    }

    @Test
    void payloadWithRegexSpecialCharactersIsNotMangled() {
        String tricky = "a$1b\\c {d} [e] (f) *+?|^";

        assertThat(render("{{payload}} and {{payload}}", tricky, Map.of()))
                .isEqualTo(tricky + " and " + tricky);
    }

    @Test
    void unknownPlaceholdersAreReportedAtCreationTimeAndLeftUntouchedAtRenderTime() {
        assertThat(renderer.firstUnknownPlaceholder(null)).isNull();
        assertThat(renderer.firstUnknownPlaceholder("")).isNull();
        assertThat(renderer.firstUnknownPlaceholder("{{payload.a}} {{header.X}} {{timestamp}} {{payload}}")).isNull();
        assertThat(renderer.firstUnknownPlaceholder("{{env.HOME}}")).isEqualTo("{{env.HOME}}");
        assertThat(renderer.firstUnknownPlaceholder("前 {{ payload }} 后 {{ eval(1) }}")).isNull();

        // 渲染时未知的占位符原样保留
        assertThat(render("{{env.HOME}}", JSON, Map.of())).isEqualTo("{{env.HOME}}");
        assertThat(render("{{ eval(1) }}", JSON, Map.of())).isEqualTo("{{ eval(1) }}");
    }

    @Test
    void headerLookupIsCaseInsensitive() {
        assertThat(render("{{header.X-GitHub-Event}}", JSON, Map.of("x-github-event", "push"))).isEqualTo("push");
    }

    @Test
    void degeneratePlaceholdersDoNotThrow() {
        // {{}} 不是占位符；{{.}} / {{payload.}} 是残缺的占位符：创建时报告出来，渲染时同样原样保留
        assertThat(renderer.firstUnknownPlaceholder("{{}}")).isNull();
        assertThat(renderer.firstUnknownPlaceholder("{{.}}")).isEqualTo("{{.}}");
        assertThat(renderer.firstUnknownPlaceholder("{{payload.}}")).isEqualTo("{{payload.}}");
        assertThat(renderer.firstUnknownPlaceholder("{{header.}} {{payload.items[0].id}}")).isEqualTo("{{header.}}");
        assertThat(renderer.firstUnknownPlaceholder("{{payload.a.}}")).isEqualTo("{{payload.a.}}");
        assertThat(renderer.firstUnknownPlaceholder("{{payload.items[0}}")).isEqualTo("{{payload.items[0}}");
        assertThat(renderer.firstUnknownPlaceholder("{{payload.items[0].id}} {{payload._a-b}} {{header.X}}")).isNull();
        assertThat(render("{{}} {{.}} {{payload.}}", JSON, Map.of())).isEqualTo("{{}} {{.}} {{payload.}}");
        assertThat(render("{{payload.a.}} {{header.}}", JSON, Map.of())).isEqualTo("{{payload.a.}} {{header.}}");
    }
}
