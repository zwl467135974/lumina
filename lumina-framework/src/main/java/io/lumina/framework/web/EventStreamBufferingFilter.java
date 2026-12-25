package io.lumina.framework.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Locale;

/**
 * 事件流（SSE）响应带 {@code X-Accel-Buffering: no}——反向代理不对它缓冲
 *
 * <p>nginx 一类的反向代理默认缓冲上游响应：事件流的分片会被攒在代理里，等连接结束或缓冲区满才交给浏览器，
 * 流式输出在页面上变成"卡一会儿、一大段"。nginx 认 {@code X-Accel-Buffering: no} 这个响应头，对这一次响应关闭缓冲；
 * 前面挂的是东方通 / 宝兰德一类的中间件或别的负载均衡时，这个头没有副作用，缓冲开关要在那一层另外关掉（见部署文档）。
 *
 * <p>按响应的实际 Content-Type 判断（{@code text/event-stream}），不按请求路径或 Accept 猜：各入口的流式接口
 * （Agent 执行 / AG-UI / 任务进度 / 公开分享 / OpenAI 兼容）不必各自记得写这一行。只加头，不碰响应体。
 *
 * <p>经 {@link EventStreamWebAutoConfiguration} 注册到所有引入 lumina-framework 的 Servlet（MVC）服务；
 * 网关（WebFlux）原样透传下游的响应头。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public class EventStreamBufferingFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Accel-Buffering";

    private static final String EVENT_STREAM = "text/event-stream";

    /** Content-Type 的头名（{@code HttpServletResponse.CONTENT_TYPE} 已从 Servlet 6 里移除） */
    private static final String CONTENT_TYPE = "Content-Type";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        filterChain.doFilter(request, new EventStreamResponse(response));
    }

    /**
     * 响应的 Content-Type 一旦是事件流，补上不缓冲的头
     *
     * <p>头要在响应提交之前设才有效；Content-Type 本身就是在第一片写出之前设的，三种设法（{@code setContentType} /
     * {@code setHeader} / {@code addHeader}）都要拦到——Spring MVC 写响应头时走的是 {@code setContentType}，
     * 直接操作 {@code HttpServletResponse} 的代码可能走另外两种。
     */
    static final class EventStreamResponse extends HttpServletResponseWrapper {

        EventStreamResponse(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void setContentType(String type) {
            super.setContentType(type);
            disableProxyBuffering(type);
        }

        @Override
        public void setHeader(String name, String value) {
            super.setHeader(name, value);
            if (isContentType(name)) {
                disableProxyBuffering(value);
            }
        }

        @Override
        public void addHeader(String name, String value) {
            super.addHeader(name, value);
            if (isContentType(name)) {
                disableProxyBuffering(value);
            }
        }

        private static boolean isContentType(String name) {
            return CONTENT_TYPE.equalsIgnoreCase(name);
        }

        private void disableProxyBuffering(String contentType) {
            if (contentType != null
                    && contentType.toLowerCase(Locale.ROOT).startsWith(EVENT_STREAM)) {
                super.setHeader(HEADER, "no");
            }
        }
    }
}
