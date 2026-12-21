package io.lumina.framework.web;

import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EventStreamExceptionResolver 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class EventStreamExceptionResolverTest {

    private final EventStreamExceptionResolver resolver = new EventStreamExceptionResolver();

    private static MockHttpServletRequest eventStreamRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Accept", "text/event-stream");
        return request;
    }

    @Test
    void businessErrorsOnEventStreamRequestsBecomeHttpStatusPlusReadableJson() throws Exception {
        // SSE 端点上的业务错误不能走 GlobalExceptionHandler 的 HTTP 200 + JSON：客户端只接受事件流，
        // 内容协商会失败变成没有消息的 500
        MockHttpServletResponse response = new MockHttpServletResponse();

        Object result = resolver.resolveException(eventStreamRequest(), response, new Object(),
                new BusinessException(ErrorCode.DUPLICATE_REQUEST));

        assertThat(result).isNotNull();
        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getContentAsString()).contains("\"errCode\":1007").contains("请求正在处理中，请勿重复提交");
    }

    @Test
    void permissionAndNotFoundErrorsKeepTheirStatus() throws Exception {
        MockHttpServletResponse forbidden = new MockHttpServletResponse();
        resolver.resolveException(eventStreamRequest(), forbidden, new Object(),
                new BusinessException(ErrorCode.FORBIDDEN));
        assertThat(forbidden.getStatus()).isEqualTo(403);

        MockHttpServletResponse missing = new MockHttpServletResponse();
        resolver.resolveException(eventStreamRequest(), missing, new Object(),
                new BusinessException(ErrorCode.AGENT_NOT_FOUND, "Agent 不存在 id=9"));
        assertThat(missing.getStatus()).isEqualTo(404);
        assertThat(missing.getContentAsString()).contains("Agent 不存在 id=9");
    }

    @Test
    void ordinaryJsonRequestsAreLeftToTheGlobalHandler() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Accept", "application/json");
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertThat(resolver.resolveException(request, response, new Object(),
                new BusinessException(ErrorCode.FORBIDDEN))).isNull();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString()).isEmpty();
    }

    @Test
    void acceptHeadersThatAllowJsonAreNotTreatedAsEventStream() {
        for (String accept : new String[]{"text/event-stream, application/json", "*/*", "application/json"}) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("Accept", accept);
            assertThat(EventStreamExceptionResolver.isEventStreamRequest(request)).as(accept).isFalse();
        }
        assertThat(EventStreamExceptionResolver.isEventStreamRequest(new MockHttpServletRequest())).isFalse();
        assertThat(EventStreamExceptionResolver.isEventStreamRequest(eventStreamRequest())).isTrue();
    }

    @Test
    void nonBusinessExceptionsAndCommittedResponsesAreNotHandledHere() {
        MockHttpServletResponse committed = new MockHttpServletResponse();
        committed.setCommitted(true);
        assertThat(resolver.resolveException(eventStreamRequest(), committed, new Object(),
                new BusinessException(ErrorCode.FORBIDDEN))).isNull();

        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(resolver.resolveException(eventStreamRequest(), response, new Object(),
                new IllegalStateException("boom"))).isNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void runsBeforeTheGlobalExceptionHandlerComposite() {
        assertThat(resolver.getOrder()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
    }
}
