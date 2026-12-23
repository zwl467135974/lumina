package io.lumina.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import org.springframework.web.util.pattern.PathPatternParser;

import java.util.Arrays;
import java.util.List;

/**
 * Gateway 配置
 *
 * <p>配置跨域、路由等。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Configuration
public class GatewayConfig {

    @Value("${lumina.gateway.cors.allowed-origins:http://localhost:3000,http://localhost:8080}")
    private List<String> allowedOrigins;

    /**
     * 跨域配置
     */
    @Bean
    public CorsWebFilter corsFilter() {
        CorsConfiguration config = new CorsConfiguration();

        config.setAllowCredentials(true);
        allowedOrigins.forEach(origin -> config.addAllowedOriginPattern(origin.trim()));
        config.addAllowedHeader("*");
        config.setMaxAge(18000L);
        config.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        // 与单体 WebMvcConfig 保持一致：跨域时脚本只读得到显式暴露的响应头
        // （分享会话的匿名会话 ID、下载文件名、审计导出的总行数与截断标记）
        config.setExposedHeaders(Arrays.asList("X-Conversation-Id", "Content-Disposition",
                "X-Export-Total", "X-Export-Truncated", "X-Export-Max-Rows"));

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource(new PathPatternParser());
        source.registerCorsConfiguration("/**", config);

        return new CorsWebFilter(source);
    }
}
