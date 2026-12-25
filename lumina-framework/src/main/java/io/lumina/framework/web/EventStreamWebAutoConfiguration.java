package io.lumina.framework.web;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 事件流响应头的 WebMvc 自动配置
 *
 * <p>为所有引入 lumina-framework 的 MVC 服务注册 {@link EventStreamBufferingFilter}：事件流响应带
 * {@code X-Accel-Buffering: no}，反向代理不缓冲它。过滤器本身不登记成 Bean（只经注册对象登记一次），
 * 排在其它过滤器之前——后面的过滤器与控制器拿到的都是会打这个头的响应。
 *
 * <p>仅对 Servlet（MVC）服务生效；WebFlux 服务（如 gateway）不加载。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@AutoConfiguration
@ConditionalOnClass(WebMvcConfigurer.class)
public class EventStreamWebAutoConfiguration {

    @Bean
    public FilterRegistrationBean<EventStreamBufferingFilter> eventStreamBufferingFilter() {
        FilterRegistrationBean<EventStreamBufferingFilter> registration =
                new FilterRegistrationBean<>(new EventStreamBufferingFilter());
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
        return registration;
    }
}
