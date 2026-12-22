package io.lumina.agent.api.controller;

import io.lumina.agent.config.AgentTriggerProperties;
import io.lumina.agent.service.WebhookTriggerService;
import io.lumina.agent.service.support.WebhookSignatureVerifier;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.R;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.audit.annotation.Audit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Webhook 入站触发 Controller（匿名，凭 HMAC 签名）
 *
 * <p>不加 {@code @RequirePermission}：访问控制由每个触发器的签名密钥承担（服务层校验签名、时间窗、nonce
 * 防重放、启用状态、租户可用性，并按触发器 + IP 限频）；白名单在 {@code lumina.whitelist.paths} 中配置
 * {@code /api/v1/public/webhooks/**}。
 *
 * <p>拒绝时返回真实的 HTTP 状态码（401 / 409 / 429 / 413）而不是平台统一的 200 + code——调用方是外部系统，
 * 它们按 HTTP 状态码决定是否重试：把限频或签名失败包装成 200 会让对方以为投递成功而丢事件。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Tag(name = "Webhook 入站触发", description = "外部系统凭签名回调触发 Agent")
@RestController
@RequestMapping("/api/v1/public/webhooks/triggers")
@RequiredArgsConstructor
public class WebhookTriggerController {

    private final WebhookTriggerService webhookTriggerService;

    private final AgentTriggerProperties triggerProperties;

    @Audit(module = "agent_trigger", action = "EXECUTE", description = "Webhook 触发")
    @Operation(summary = "接收外部系统的 Webhook 回调并触发 Agent")
    @PostMapping("/{token}")
    public R<Map<String, Object>> trigger(@PathVariable("token") String token, HttpServletRequest request)
            throws IOException {
        byte[] body = readBody(request);
        String taskUuid = webhookTriggerService.accept(token,
                request.getHeader(WebhookSignatureVerifier.HEADER_TIMESTAMP),
                request.getHeader(WebhookSignatureVerifier.HEADER_NONCE),
                request.getHeader(WebhookSignatureVerifier.HEADER_SIGNATURE),
                body, headers(request), ClientIpSupport.resolve(request));
        return R.success(Map.of("accepted", true, "taskUuid", taskUuid));
    }

    /**
     * 其余方法一律 405（带 Allow: POST）。平台全局约定是 HTTP 200 + body.code，但这里的调用方是外部系统，
     * 只认状态码：方法用错时返回 200 会让对方以为投递成功。不支持的到不了控制器级的 @ExceptionHandler，
     * 所以显式映射。
     */
    @Operation(summary = "Webhook 回调只接受 POST", hidden = true)
    @RequestMapping(method = {RequestMethod.GET, RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE},
            value = "/{token}")
    public ResponseEntity<R<Void>> methodNotAllowed() {
        return ResponseEntity.status(HttpServletResponse.SC_METHOD_NOT_ALLOWED)
                .allow(HttpMethod.POST)
                .body(R.fail(HttpServletResponse.SC_METHOD_NOT_ALLOWED, "Webhook 回调只接受 POST"));
    }

    /**
     * 业务拒绝以对应的 HTTP 状态码返回（见类注释）
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<R<Void>> rejected(BusinessException e) {
        log.warn("Webhook 触发被拒绝: errCode={}, msg={}", e.getErrorCode(), e.getMessage());
        int status = e.getCode() != null && e.getCode() >= 400 && e.getCode() < 600 ? e.getCode() : 400;
        return ResponseEntity.status(status)
                .body(e.getErrorCode() != null ? R.fail(e.getErrorCode(), e.getMessage())
                        : R.fail(e.getCode(), e.getMessage()));
    }

    /**
     * 读取报文原始字节（签名要求逐字节一致，不能经过字符集转换）；超过上限直接拒绝，不读入内存
     */
    private byte[] readBody(HttpServletRequest request) throws IOException {
        int max = triggerProperties.getWebhook().getMaxBodyBytes();
        int declared = request.getContentLength();
        if (declared > max) {
            throw new BusinessException(ErrorCode.AGENT_TRIGGER_WEBHOOK_TOO_LARGE);
        }
        InputStream in = request.getInputStream();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(
                declared > 0 ? Math.min(declared, max) : 4096);
        byte[] chunk = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(chunk)) != -1) {
            total += read;
            if (total > max) {
                throw new BusinessException(ErrorCode.AGENT_TRIGGER_WEBHOOK_TOO_LARGE);
            }
            buffer.write(chunk, 0, read);
        }
        return buffer.toByteArray();
    }

    /** 模板里的 {@code {{header.*}}} 不区分大小写：统一成小写键 */
    private static Map<String, String> headers(HttpServletRequest request) {
        Map<String, String> headers = new HashMap<>();
        Enumeration<String> names = request.getHeaderNames();
        while (names != null && names.hasMoreElements()) {
            String name = names.nextElement();
            headers.put(name.toLowerCase(Locale.ROOT), request.getHeader(name));
        }
        return headers;
    }

}
