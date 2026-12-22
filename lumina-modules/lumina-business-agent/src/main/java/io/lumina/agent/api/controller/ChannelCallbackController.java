package io.lumina.agent.api.controller;

import io.lumina.agent.channel.ChannelCallback;
import io.lumina.agent.channel.ChannelResponse;
import io.lumina.agent.config.InboundChannelProperties;
import io.lumina.agent.service.ChannelCallbackService;
import io.lumina.common.exception.BusinessException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * IM 平台回调 Controller（匿名，凭平台签名 / 加密）
 *
 * <p>不加 {@code @RequirePermission}：访问控制由每个通道的平台凭据承担（适配器验签解密，服务层校验
 * 启用状态、租户可用性并去重限频）；白名单在 {@code lumina.whitelist.paths} 中配置
 * {@code /api/v1/public/channels/**}。
 *
 * <p>回调地址：{@code /api/v1/public/channels/{type}/{token}}，{@code type} 为 DINGTALK / WECOM / FEISHU
 * （不区分大小写），{@code token} 为通道的回调标识。GET 用于平台配置回调地址时的验证，POST 用于消息 / 事件。
 *
 * <p>应答内容由适配器给出并原样写出（企微要纯文本 {@code success}、飞书要 JSON、钉钉只看状态码）；
 * 拒绝时返回真实的 HTTP 状态码（401 / 409 / 404 / 413）——平台按状态码决定是否重试，
 * 把校验失败包装成 200 会让平台以为投递成功。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Tag(name = "IM 通道回调", description = "钉钉 / 企业微信 / 飞书把用户消息回调到这里（匿名，凭平台签名）")
@RestController
@RequestMapping("/api/v1/public/channels")
@RequiredArgsConstructor
public class ChannelCallbackController {

    private final ChannelCallbackService callbackService;

    private final InboundChannelProperties properties;

    @Operation(summary = "接收 IM 平台回调（GET：回调地址验证；POST：消息 / 事件）")
    @RequestMapping(method = {RequestMethod.GET, RequestMethod.POST}, value = "/{type}/{token}")
    public ResponseEntity<byte[]> handle(@PathVariable("type") String type,
                                         @PathVariable("token") String token,
                                         HttpServletRequest request) throws IOException {
        ChannelCallback callback = new ChannelCallback(request.getMethod(), query(request),
                RawBodyReader.headers(request), RawBodyReader.read(request, properties.getMaxBodyBytes()));
        ChannelResponse response = callbackService.handle(type, token, callback);
        return write(response.status(), response.contentType(), response.body());
    }

    /**
     * 其余方法一律 405（带 Allow）。回调调用方是外部平台，只认状态码；不支持的到不了控制器级的
     * {@code @ExceptionHandler}，所以显式映射。
     */
    @Operation(summary = "IM 回调只接受 GET / POST", hidden = true)
    @RequestMapping(method = {RequestMethod.PUT, RequestMethod.PATCH, RequestMethod.DELETE,
            RequestMethod.HEAD, RequestMethod.OPTIONS}, value = "/{type}/{token}")
    public ResponseEntity<byte[]> methodNotAllowed() {
        return ResponseEntity.status(HttpServletResponse.SC_METHOD_NOT_ALLOWED)
                .allow(HttpMethod.GET, HttpMethod.POST)
                .header(HttpHeaders.CONTENT_TYPE, ChannelResponse.TEXT)
                .body("IM 回调只接受 GET / POST".getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 业务拒绝以对应的 HTTP 状态码返回（见类注释）
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<byte[]> rejected(BusinessException e) {
        log.warn("IM 回调被拒绝: errCode={}, msg={}", e.getErrorCode(), e.getMessage());
        int status = e.getCode() != null && e.getCode() >= 400 && e.getCode() < 600 ? e.getCode() : 400;
        return write(status, ChannelResponse.TEXT, e.getMessage() == null ? "rejected" : e.getMessage());
    }

    /**
     * 以 UTF-8 字节写出：适配器给的 Content-Type 都带 charset；没给内容的成功应答不设 Content-Type。
     * 不能交给 StringHttpMessageConverter——它对 text/plain 默认用 ISO-8859-1，中文提示会变成问号
     */
    private static ResponseEntity<byte[]> write(int status, String contentType, String body) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (contentType != null) {
            builder.header(HttpHeaders.CONTENT_TYPE, contentType);
        }
        byte[] bytes = body == null || body.isEmpty() ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
        return builder.body(bytes);
    }

    private static Map<String, String> query(HttpServletRequest request) {
        Map<String, String> query = new HashMap<>();
        request.getParameterMap().forEach((name, values) -> {
            if (values != null && values.length > 0) {
                query.put(name, values[0]);
            }
        });
        return query;
    }
}
