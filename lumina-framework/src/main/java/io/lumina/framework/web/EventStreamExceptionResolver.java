package io.lumina.framework.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.R;
import io.lumina.common.exception.BaseException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * SSE 请求的异常解析器（排在 {@code GlobalExceptionHandler} 之前）
 *
 * <p>{@code GlobalExceptionHandler} 按项目约定返回 HTTP 200 + {@code R} JSON，由客户端按响应体里的
 * {@code code} 处理业务错误。但 SSE 端点（{@code produces = text/event-stream}）的客户端只发送
 * {@code Accept: text/event-stream}：JSON 响应体过不了内容协商，异常处理器写出时会抛
 * {@code HttpMediaTypeNotAcceptableException}，最终变成没有可读消息的 HTTP 500。
 *
 * <p>对只接受事件流的请求，这里直接把 {@code BaseException} 写成一个"非 2xx HTTP 状态 + {@code R} JSON"
 * 的响应（例如重复提交 409、Agent 不存在 404、无权限 403）。前端的 SSE 客户端在 {@code onopen} 阶段
 * 看到状态码非 2xx，读响应体里的 {@code msg} 展示给用户。其它请求（接受 JSON 的普通接口）不受影响，
 * 仍由 {@code GlobalExceptionHandler} 处理。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
public class EventStreamExceptionResolver implements HandlerExceptionResolver, Ordered {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response,
                                         Object handler, Exception ex) {
        if (response.isCommitted() || !(ex instanceof BaseException base) || !isEventStreamRequest(request)) {
            return null;
        }
        ErrorCode errorCode = base.getErrorCode();
        int status = resolveStatus(base, errorCode);
        String message = base.getMessage() != null && !base.getMessage().isBlank()
                ? base.getMessage()
                : (errorCode != null ? errorCode.getMessage() : "请求失败");
        R<Void> body = new R<>(status, message, null);
        body.setErrCode(errorCode != null ? errorCode.getCode() : status);
        try {
            response.reset();
            response.setStatus(status);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write(OBJECT_MAPPER.writeValueAsString(body));
        } catch (IOException e) {
            log.warn("写出 SSE 请求的错误响应失败: {}", e.getMessage());
            return null;
        }
        log.warn("SSE 请求失败，按 HTTP {} 返回错误体: errCode={}, msg={}", status, body.getErrCode(), message);
        return new ModelAndView();
    }

    /**
     * 只接受事件流的请求（前端 fetchEventSource 发送的 Accept 只有 text/event-stream）
     */
    static boolean isEventStreamRequest(HttpServletRequest request) {
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        if (accept == null) {
            return false;
        }
        String lower = accept.toLowerCase(Locale.ROOT);
        return lower.contains(MediaType.TEXT_EVENT_STREAM_VALUE)
                && !lower.contains(MediaType.APPLICATION_JSON_VALUE)
                && !lower.contains(MediaType.ALL_VALUE);
    }

    private static int resolveStatus(BaseException base, ErrorCode errorCode) {
        if (errorCode != null) {
            return errorCode.getHttpStatus();
        }
        Integer code = base.getCode();
        return code != null && code >= 400 && code < 600 ? code : 500;
    }

    @Override
    public int getOrder() {
        // 必须先于 GlobalExceptionHandler 的复合解析器（order=0）执行
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
