package io.lumina.agent.tool.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 工具参数预览单元测试：凭据脱敏 + 截断 + fail-safe
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ToolParamsPreviewTest {

    @Test
    void masksCredentialValuesRecursively() {
        String params = "{\"url\":\"https://api.example.com\",\"Authorization\":\"Bearer abc\","
                + "\"headers\":{\"X-Api-Key\":\"k-123\",\"Content-Type\":\"application/json\"},"
                + "\"items\":[{\"password\":\"p@ss\",\"name\":\"ok\"}]}";

        String preview = ToolParamsPreview.of(params);

        assertThat(preview)
                .doesNotContain("Bearer abc", "k-123", "p@ss")
                .contains("******", "application/json", "\"name\":\"ok\"");
        // 原有键保留，便于审批人看懂参数结构
        assertThat(preview).contains("\"Authorization\"", "\"X-Api-Key\"", "\"password\"");
    }

    @Test
    void tokenSuffixMatchedButMaxTokensNot() {
        String params = "{\"access_token\":\"t1\",\"api-key\":\"k1\",\"db_password\":\"p1\","
                + "\"clientSecret\":\"s1\",\"maxTokens\":4096,\"tokenCount\":3}";

        String preview = ToolParamsPreview.of(params);

        assertThat(preview)
                .doesNotContain("\"t1\"", "\"k1\"", "\"p1\"", "\"s1\"")
                .contains("\"maxTokens\":4096", "\"tokenCount\":3");
    }

    @Test
    void truncatesToMaxLength() {
        String params = "{\"text\":\"" + "a".repeat(2000) + "\"}";

        String preview = ToolParamsPreview.of(params);

        assertThat(preview).hasSize(ToolParamsPreview.MAX_LENGTH).startsWith("{\"text\":\"aaaa").endsWith("…");
    }

    @Test
    void nonJsonFallsBackToPlaceholder() {
        // 无法按键脱敏时不能回显原文
        assertThat(ToolParamsPreview.of("not-json secret")).doesNotContain("secret").isEqualTo("<参数预览不可用>");
    }

    @Test
    void emptyInputReturnsEmptyObject() {
        assertThat(ToolParamsPreview.of(null)).isEqualTo("{}");
        assertThat(ToolParamsPreview.of("")).isEqualTo("{}");
    }
}
