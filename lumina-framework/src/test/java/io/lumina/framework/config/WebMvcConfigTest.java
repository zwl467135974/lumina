package io.lumina.framework.config;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * WebMvcConfig 单元测试
 *
 * <p>跨域时浏览器只让脚本读到显式暴露的响应头：分享会话的匿名会话 ID、下载文件名、审计导出的
 * 总行数 / 截断标记都走响应头回来，漏暴露不会报错，只会让前端功能悄悄失效——这里钉住清单。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class WebMvcConfigTest {

    @Test
    void exposedHeadersCoverConversationShareDownloadsAndExportInfo() {
        WebMvcConfig config = new WebMvcConfig();
        ReflectionTestUtils.setField(config, "allowedOrigins", new String[]{"http://localhost:5173"});
        CorsRegistry registry = new CorsRegistry();

        config.addCorsMappings(registry);

        // getCorsConfigurations() 是 protected：这里是唯一能拿到注册结果的入口
        Map<String, CorsConfiguration> mappings = ReflectionTestUtils.invokeMethod(registry, "getCorsConfigurations");
        assertThat(mappings).isNotNull();
        CorsConfiguration cors = mappings.get("/**");
        assertThat(cors).as("a mapping for all paths").isNotNull();
        assertThat(cors.getExposedHeaders()).containsExactlyInAnyOrder(
                "X-Conversation-Id", "Content-Disposition",
                "X-Export-Total", "X-Export-Truncated", "X-Export-Max-Rows");
        assertThat(cors.getAllowCredentials()).isTrue();
        assertThat(cors.getAllowedOriginPatterns()).containsExactly("http://localhost:5173");
    }
}
