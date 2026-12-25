package io.lumina.framework.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EventStreamBufferingFilter 单元测试
 *
 * <p>固定住：响应的 Content-Type 是事件流时带 {@code X-Accel-Buffering: no}（三种设 Content-Type 的写法都算），
 * 其它响应不带；只加头，不碰响应体。反向代理缓冲事件流的后果在单测里看不到——它是"页面上流式输出变成一坨一坨"，
 * 只有带着这个头经过 nginx 才验得出来，所以这里把头钉住。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class EventStreamBufferingFilterTest {

    private static MockHttpServletResponse through(FilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        new EventStreamBufferingFilter().doFilter(new MockHttpServletRequest(), response, chain);
        return response;
    }

    private static HttpServletResponse http(jakarta.servlet.ServletResponse response) {
        return (HttpServletResponse) response;
    }

    @Test
    void eventStreamResponsesAskProxiesNotToBuffer() throws Exception {
        // Spring MVC 写响应头走的写法
        MockHttpServletResponse viaSetContentType = through((req, res) -> {
            res.setContentType("text/event-stream");
            res.setCharacterEncoding("UTF-8");
            res.getWriter().write("data: hello\n\n");
        });
        assertThat(viaSetContentType.getHeader(EventStreamBufferingFilter.HEADER)).isEqualTo("no");
        assertThat(viaSetContentType.getContentType()).isEqualTo("text/event-stream;charset=UTF-8");
        assertThat(viaSetContentType.getContentAsString()).isEqualTo("data: hello\n\n");

        // 直接操作 HttpServletResponse 的代码可能走另外两种
        MockHttpServletResponse viaSetHeader = through((req, res) ->
                http(res).setHeader("Content-Type", "text/event-stream;charset=UTF-8"));
        assertThat(viaSetHeader.getHeader(EventStreamBufferingFilter.HEADER)).isEqualTo("no");

        MockHttpServletResponse viaAddHeader = through((req, res) ->
                http(res).addHeader("Content-Type", "TEXT/EVENT-STREAM"));
        assertThat(viaAddHeader.getHeader(EventStreamBufferingFilter.HEADER)).isEqualTo("no");
    }

    @Test
    void otherResponsesAreLeftAlone() throws Exception {
        MockHttpServletResponse response = through((req, res) -> {
            res.setContentType("application/json");
            res.getWriter().write("{\"ok\":true}");
        });

        assertThat(response.getHeader(EventStreamBufferingFilter.HEADER)).isNull();
        assertThat(response.getContentType()).isEqualTo("application/json");
        assertThat(response.getContentAsString()).isEqualTo("{\"ok\":true}");
    }

    @Test
    void onlyTheContentTypeDecides() throws Exception {
        MockHttpServletResponse response = through((req, res) -> {
            http(res).setHeader("Accept", "text/event-stream");
            http(res).setHeader("X-Content-Type-Options", "nosniff");
            res.setContentType("text/plain");
        });

        // 不按请求或别的头上的字样猜：Content-Type 是什么就是什么
        assertThat(response.getHeader(EventStreamBufferingFilter.HEADER)).isNull();
    }

    @Test
    void registrationCoversEveryUrlAndRunsBeforeTheOtherFilters() {
        var registration = new EventStreamWebAutoConfiguration().eventStreamBufferingFilter();

        assertThat(registration.getUrlPatterns()).containsExactly("/*");
        assertThat(registration.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE + 100);
        assertThat(registration.getFilter()).isInstanceOf(EventStreamBufferingFilter.class);
    }
}
