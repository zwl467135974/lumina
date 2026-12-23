package io.lumina.gateway.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * GatewayConfig 单元测试
 *
 * <p>网关自己处理跨域时不经过单体的 WebMvcConfig，暴露的响应头清单要与单体保持一致
 * （分享会话的匿名会话 ID、下载文件名、审计导出的总行数 / 截断标记）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class GatewayConfigTest {

    @Test
    void corsFilterExposesSameHeadersAsStandalone() {
        GatewayConfig gatewayConfig = new GatewayConfig();
        ReflectionTestUtils.setField(gatewayConfig, "allowedOrigins",
                List.of("http://localhost:3000", " http://localhost:8080 "));

        CorsWebFilter filter = gatewayConfig.corsFilter();

        UrlBasedCorsConfigurationSource source = (UrlBasedCorsConfigurationSource)
                ReflectionTestUtils.getField(filter, "configSource");
        assertThat(source).isNotNull();
        CorsConfiguration cors = source.getCorsConfiguration(MockServerWebExchange.from(
                MockServerHttpRequest.get("http://localhost/api/v1/audit-logs/export").build()));
        assertThat(cors).as("a mapping for all paths").isNotNull();
        assertThat(cors.getExposedHeaders()).containsExactlyInAnyOrder(
                "X-Conversation-Id", "Content-Disposition",
                "X-Export-Total", "X-Export-Truncated", "X-Export-Max-Rows");
        assertThat(cors.getAllowCredentials()).isTrue();
        assertThat(cors.getAllowedOriginPatterns())
                .containsExactly("http://localhost:3000", "http://localhost:8080");
        assertThat(cors.getAllowedMethods()).contains("GET", "POST", "PUT", "DELETE", "OPTIONS");
    }

    @Test
    void emptyOriginsStillProduceAFilter() {
        GatewayConfig gatewayConfig = new GatewayConfig();
        ReflectionTestUtils.setField(gatewayConfig, "allowedOrigins", Collections.emptyList());

        assertThat(gatewayConfig.corsFilter()).isNotNull();
    }
}
