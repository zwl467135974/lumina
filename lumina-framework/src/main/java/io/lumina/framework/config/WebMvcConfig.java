package io.lumina.framework.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web MVC 配置
 *
 * <p>配置跨域、拦截器等。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    @Value("${lumina.cors.allowed-origins:http://localhost:5173}")
    private String[] allowedOrigins;

    /**
     * 跨域配置
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns(allowedOrigins)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                // 跨域时浏览器只让脚本读到 CORS 安全清单里的响应头，其余必须显式暴露：
                // 公开分享对话通过响应头返回匿名会话 ID；文件下载的文件名在 Content-Disposition；
                // 审计导出用 X-Export-* 带回总行数与截断标记
                .exposedHeaders("X-Conversation-Id", "Content-Disposition",
                        "X-Export-Total", "X-Export-Truncated", "X-Export-Max-Rows")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
