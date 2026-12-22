package io.lumina.agent.channel;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 通道适配器共用的出站 HTTP 客户端（JDK HttpClient，不引入任何 IM SDK）
 *
 * <p>固定策略：连接 5 秒、请求 15 秒超时；不跟随重定向（回复地址来自平台回调，重定向会把凭据带到别处）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Component
public class ChannelHttp {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private static final int MAX_BODY_CHARS = 64 * 1024;

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /**
     * @param status HTTP 状态码；网络异常时为 0
     * @param body   响应体
     */
    public record HttpResult(int status, String body) {

        public boolean isSuccess() {
            return status >= 200 && status < 300;
        }
    }

    public HttpResult get(String url) {
        return send(HttpRequest.newBuilder(URI.create(url)).timeout(REQUEST_TIMEOUT).GET().build());
    }

    public HttpResult postJson(String url, Map<String, String> headers, String json) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json;charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(json == null ? "{}" : json, StandardCharsets.UTF_8));
        headers.forEach(builder::header);
        return send(builder.build());
    }

    public HttpResult postForm(String url, Map<String, String> form) {
        String body = form.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return send(request);
    }

    /**
     * 网络异常不抛出：调用方只拿到 {@code status=0}，由适配器换算成平台无关的失败说明。
     * 响应体超长时截断——平台回包都是短 JSON，超长只可能是打错了地址。
     */
    private HttpResult send(HttpRequest request) {
        try {
            HttpResponse<String> response = client.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String body = response.body();
            if (body != null && body.length() > MAX_BODY_CHARS) {
                body = body.substring(0, MAX_BODY_CHARS);
            }
            return new HttpResult(response.statusCode(), body == null ? "" : body);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new HttpResult(0, "");
        }
    }

    public static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    /** 只允许 https 且主机名以给定后缀结尾的地址（回复地址来自回调报文，必须限定在平台域名内） */
    public static void requirePlatformHost(String url, String hostSuffix) {
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url);
        } catch (IllegalArgumentException e) {
            throw new ChannelSendException("回复地址非法");
        }
        String host = uri.getHost();
        boolean allowed = "https".equalsIgnoreCase(uri.getScheme()) && host != null
                && (host.equalsIgnoreCase(hostSuffix) || host.toLowerCase(java.util.Locale.ROOT).endsWith("." + hostSuffix));
        if (!allowed) {
            throw new ChannelSendException("回复地址不在平台域名内");
        }
    }
}
