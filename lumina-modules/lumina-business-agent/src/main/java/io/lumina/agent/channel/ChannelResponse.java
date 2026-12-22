package io.lumina.agent.channel;

/**
 * 回给 IM 平台的 HTTP 响应
 *
 * <p>平台的回调应答有各自的格式约定（企微要纯文本 {@code success}、飞书要 JSON、钉钉只看状态码），
 * 所以由适配器给出应答内容，控制器原样写出。
 *
 * @param status      HTTP 状态码
 * @param contentType Content-Type（null 表示不设置）
 * @param body        响应体
 * @author Lumina Team
 * @since 3.15.0
 */
public record ChannelResponse(int status, String contentType, String body) {

    public static final String JSON = "application/json;charset=UTF-8";

    public static final String TEXT = "text/plain;charset=UTF-8";

    public static ChannelResponse ok() {
        return new ChannelResponse(200, null, "");
    }

    public static ChannelResponse text(String body) {
        return new ChannelResponse(200, TEXT, body == null ? "" : body);
    }

    public static ChannelResponse json(String body) {
        return new ChannelResponse(200, JSON, body == null ? "" : body);
    }
}
