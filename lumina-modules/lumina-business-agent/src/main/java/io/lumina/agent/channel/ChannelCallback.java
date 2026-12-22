package io.lumina.agent.channel;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * IM 平台回调的原始请求
 *
 * <p>只承载"平台发了什么"，不含任何平台语义：验签、解密、字段提取都在各通道适配器里完成。
 * 请求头键统一为小写，查询参数保持原样。
 *
 * @param method  HTTP 方法（GET / POST）
 * @param query   查询参数
 * @param headers 请求头（键为小写）
 * @param body    请求体原始字节
 * @author Lumina Team
 * @since 3.15.0
 */
public record ChannelCallback(String method, Map<String, String> query, Map<String, String> headers, byte[] body) {

    public ChannelCallback {
        query = query == null ? Map.of() : Map.copyOf(query);
        headers = headers == null ? Map.of() : Map.copyOf(headers);
        body = body == null ? new byte[0] : body;
    }

    public boolean isGet() {
        return "GET".equalsIgnoreCase(method);
    }

    public boolean isPost() {
        return "POST".equalsIgnoreCase(method);
    }

    public String query(String name) {
        String value = query.get(name);
        return value == null ? null : value.trim();
    }

    public String header(String name) {
        String value = headers.get(name.toLowerCase(java.util.Locale.ROOT));
        return value == null ? null : value.trim();
    }

    public String bodyText() {
        return new String(body, StandardCharsets.UTF_8);
    }
}
