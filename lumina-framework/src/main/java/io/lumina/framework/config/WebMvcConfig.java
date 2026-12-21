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
                // 公开分享对话通过响应头返回匿名会话 ID，跨域时需显式暴露给前端
                .exposedHeaders("X-Conversation-Id")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
