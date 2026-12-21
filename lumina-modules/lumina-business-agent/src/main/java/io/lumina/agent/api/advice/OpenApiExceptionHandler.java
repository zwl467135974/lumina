package io.lumina.agent.api.advice;

import io.lumina.agent.api.controller.A2aController;
import io.lumina.agent.api.controller.OpenAiCompatController;
import io.lumina.common.exception.BaseException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * 开放协议面（/v1/**）的异常处理器
 *
 * <p>OpenAI 兼容与 A2A 端点的客户端是标准 SDK，只认 OpenAI 线格式：
 * {@code {"error": {"message", "type", "code"}}} 加真实的 HTTP 状态码。
 * {@code GlobalExceptionHandler} 回的是 HTTP 200 + Lumina 响应体，SDK 无法识别。
 *
 * <p>Controller 内部已经自己写了业务错误的 OpenAI 错误体；这里只负责在进入 Controller
 * 之前抛出的异常——参数校验失败（400）、未认证（401）、Token 缺少 execute scope（403）。
 * 优先级高于全局处理器，且只作用于这两个 Controller。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {OpenAiCompatController.class, A2aController.class})
public class OpenApiExceptionHandler {

    private static final String TYPE_INVALID_REQUEST = "invalid_request_error";

    private static final String TYPE_SERVER_ERROR = "server_error";

    /**
     * 业务 / 基础异常：HTTP 状态取异常 code
     */
    @ExceptionHandler(BaseException.class)
    public ResponseEntity<Map<String, Object>> handleBaseException(BaseException e) {
        int status = e.getCode() != null ? e.getCode() : 500;
        if (status >= 500) {
            log.error("开放协议端点处理失败: status={}, error={}", status, e.getMessage(), e);
            return error(status, "Internal error", TYPE_SERVER_ERROR, "internal_error");
        }
        log.warn("开放协议端点拒绝请求: status={}, error={}", status, e.getMessage());
        return error(status, e.getMessage(), TYPE_INVALID_REQUEST, codeFor(status));
    }

    /**
     * 参数校验失败（@Valid）
     */
    @ExceptionHandler(BindException.class)
    public ResponseEntity<Map<String, Object>> handleValidationException(BindException e) {
        String detail = e.getBindingResult().getFieldErrors().stream()
                .map(fieldError -> fieldError.getField() + " " + fieldError.getDefaultMessage())
                .collect(Collectors.joining("; "));
        log.warn("开放协议端点参数校验失败: {}", detail);
        return error(400, "Invalid request: " + detail, TYPE_INVALID_REQUEST, "invalid_request");
    }

    /**
     * 请求体不可读（JSON 格式错误）
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleUnreadableBody(HttpMessageNotReadableException e) {
        log.warn("开放协议端点请求体解析失败: {}", e.getMessage());
        return error(400, "Invalid request: malformed JSON body", TYPE_INVALID_REQUEST, "invalid_request");
    }

    /**
     * 其余 Spring MVC 请求级错误按它自己的状态码回；真正的未知异常回 500 且不暴露内部信息
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleException(Exception e) {
        if (e instanceof ErrorResponse errorResponse) {
            int status = errorResponse.getStatusCode().value();
            log.warn("开放协议端点请求不被接受: status={}, error={}", status, e.getMessage());
            return error(status, "Invalid request: " + e.getMessage(), TYPE_INVALID_REQUEST, "invalid_request");
        }
        log.error("开放协议端点未知异常", e);
        return error(500, "Internal error", TYPE_SERVER_ERROR, "internal_error");
    }

    private static String codeFor(int status) {
        return switch (status) {
            case 401 -> "invalid_api_key";
            case 403 -> "permission_denied";
            case 404 -> "not_found";
            default -> "invalid_request";
        };
    }

    private static ResponseEntity<Map<String, Object>> error(int status, String message, String type, String code) {
        Map<String, Object> body = Map.of("error", Map.of(
                "message", message != null ? message : "unknown error",
                "type", type,
                "code", code
        ));
        return ResponseEntity.status(status).body(body);
    }
}
