package io.lumina.agent.channel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.common.core.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 钉钉企业内部机器人（HTTP 回调模式）适配器
 *
 * <p>接收：{@code POST /v1.0/chatbot/messages} 形态的回调——请求头 {@code timestamp}（毫秒，1 小时内有效）
 * 与 {@code sign = Base64(HMAC-SHA256(appSecret, timestamp + "\n" + appSecret))}；群聊只有 @ 机器人 的消息
 * 才带 {@code isInAtList=true}。
 *
 * <p>回复：用回调里带的 {@code sessionWebhook} 主动发 markdown（与自定义机器人 webhook 同一格式）。
 * 被动应答（HTTP 响应体直接带回复）的格式没有经过真机验证，不使用：应答只回 200，回答一律主动发送。
 *
 * <p>凭据：{@code appSecret}（验签，必填）、{@code appKey}（调用平台接口验证凭据时需要，选填）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DingTalkChannel implements InboundChannel {

    public static final String TYPE = InboundChannelDO.TYPE_DINGTALK;

    static final Duration MAX_CLOCK_SKEW = Duration.ofHours(1);

    static final String ACCESS_TOKEN_URL = "https://api.dingtalk.com/v1.0/oauth2/accessToken";

    static final String REPLY_HOST_SUFFIX = "dingtalk.com";

    private static final String NAME = "钉钉";

    private static final Set<String> REQUIRED = Set.of("appSecret");

    private static final Set<String> OPTIONAL = Set.of("appKey");

    private static final String REPLY_TITLE = "Lumina";

    private static final int MIN_SECRET_LENGTH = 16;

    private final ChannelHttp http;

    private final ObjectMapper objectMapper;

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public Set<String> requiredSecretKeys() {
        return REQUIRED;
    }

    @Override
    public Set<String> optionalSecretKeys() {
        return OPTIONAL;
    }

    @Override
    public List<String> validateSecrets(JsonNode secrets) {
        List<String> problems = ChannelSupport.checkKeys(secrets, REQUIRED, OPTIONAL, NAME);
        String appSecret = ChannelSupport.secret(secrets, "appSecret");
        if (appSecret != null && appSecret.length() < MIN_SECRET_LENGTH) {
            problems.add(NAME + " appSecret 长度异常（应为机器人的 AppSecret）");
        }
        return problems;
    }

    @Override
    public ChannelCallbackResult parse(ChannelCallback callback, JsonNode secrets) {
        if (!callback.isPost()) {
            return rejected("只接受 POST");
        }
        String appSecret = ChannelSupport.secret(secrets, "appSecret");
        String timestamp = callback.header("timestamp");
        String sign = callback.header("sign");
        if (appSecret == null || timestamp == null || sign == null) {
            return rejected("缺少 timestamp / sign 签名头");
        }
        long millis;
        try {
            millis = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            return rejected("timestamp 非法");
        }
        if (Duration.between(Instant.ofEpochMilli(millis), Instant.now()).abs().compareTo(MAX_CLOCK_SKEW) > 0) {
            return rejected("timestamp 超出允许的时间偏差");
        }
        String expected = Base64.getEncoder().encodeToString(
                ChannelCrypto.hmacSha256(appSecret.getBytes(StandardCharsets.UTF_8), timestamp + "\n" + appSecret));
        if (!ChannelCrypto.constantTimeEquals(expected, sign) && !ChannelCrypto.constantTimeEquals(expected, urlDecode(sign))) {
            log.warn("钉钉回调签名校验失败");
            return rejected("签名不匹配");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(callback.bodyText());
        } catch (Exception e) {
            return rejected("报文不是合法的 JSON");
        }
        if (root == null || !root.isObject()) {
            return rejected("报文不是 JSON 对象");
        }

        String msgType = root.path("msgtype").asText("");
        if (!"text".equals(msgType)) {
            return new ChannelCallbackResult.Ignored("不支持的钉钉消息类型: " + msgType);
        }
        boolean group = "2".equals(root.path("conversationType").asText(""));
        if (group && !root.path("isInAtList").asBoolean(false)) {
            return new ChannelCallbackResult.Ignored("群聊消息未 @ 机器人");
        }
        String text = root.path("text").path("content").asText("").trim();
        String userId = firstNonBlank(root, "senderStaffId", "senderId");
        String messageId = ChannelSupport.nonBlank(root, "msgId");
        if (text.isEmpty() || userId == null || messageId == null) {
            // 机器人发布前 senderStaffId 为空；其余缺字段的情况一律当作无需处理
            return new ChannelCallbackResult.Ignored("消息缺少可识别的发送者或正文为空");
        }
        InboundMessage message = new InboundMessage(messageId, userId,
                root.path("senderNick").asText(""), root.path("conversationId").asText(""),
                group, text, parseCreateAt(root.path("createAt").asText(null), millis),
                root.path("sessionWebhook").asText(null));
        return new ChannelCallbackResult.Messages(List.of(message));
    }

    @Override
    public ChannelResponse ack() {
        return ChannelResponse.ok();
    }

    @Override
    public void send(JsonNode secrets, InboundMessage message, String text) {
        // 回复地址来自回调报文：只允许打到钉钉域名，不跟随重定向
        ChannelHttp.requirePlatformHost(message.replyAddress(), REPLY_HOST_SUFFIX);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("msgtype", "markdown");
        ObjectNode markdown = body.putObject("markdown");
        markdown.put("title", REPLY_TITLE);
        markdown.put("text", text);
        ChannelHttp.HttpResult result = http.postJson(message.replyAddress(), Map.of(), body.toString());
        JsonNode node = readQuietly(result.body());
        int errcode = node.path("errcode").asInt(-1);
        if (result.isSuccess() && errcode == 0) {
            return;
        }
        throw new ChannelSendException("钉钉回复失败: http=" + result.status() + ", errcode=" + errcode
                + ", errmsg=" + node.path("errmsg").asText(""));
    }

    @Override
    public ChannelVerifyResult verify(JsonNode secrets) {
        String appKey = ChannelSupport.secret(secrets, "appKey");
        String appSecret = ChannelSupport.secret(secrets, "appSecret");
        if (appKey == null) {
            return ChannelVerifyResult.ok("appSecret 已配置；未填写 appKey，未调用钉钉接口验证");
        }
        ObjectNode body = objectMapper.createObjectNode();
        body.put("appKey", appKey);
        body.put("appSecret", appSecret);
        ChannelHttp.HttpResult result = http.postJson(ACCESS_TOKEN_URL, Map.of(), body.toString());
        JsonNode node = readQuietly(result.body());
        if (result.status() == 0) {
            return ChannelVerifyResult.fail("无法连接钉钉开放平台（网络超时或被拦截）");
        }
        String accessToken = node.path("accessToken").asText(null);
        if (result.isSuccess() && accessToken != null && !accessToken.isEmpty()) {
            return ChannelVerifyResult.ok("已获取 accessToken，有效期 " + node.path("expireIn").asLong(0) + " 秒");
        }
        return ChannelVerifyResult.fail("钉钉返回: code=" + node.path("code").asText("") + ", message="
                + node.path("message").asText("") + "（http " + result.status() + "）");
    }

    @Override
    public int maxMessageChars() {
        return 3500;
    }

    private static ChannelCallbackResult.Rejected rejected(String reason) {
        return new ChannelCallbackResult.Rejected(ErrorCode.CHANNEL_CALLBACK_REJECTED, reason);
    }

    private JsonNode readQuietly(String body) {
        try {
            JsonNode node = objectMapper.readTree(body == null ? "" : body);
            return node == null ? objectMapper.createObjectNode() : node;
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    private static String urlDecode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private static String firstNonBlank(JsonNode parent, String... fields) {
        for (String field : fields) {
            String value = ChannelSupport.nonBlank(parent, field);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /** createAt 是毫秒字符串；缺失时退回签名头里的 timestamp */
    private static Instant parseCreateAt(String createAt, long fallbackMillis) {
        try {
            return createAt == null ? Instant.ofEpochMilli(fallbackMillis) : Instant.ofEpochMilli(Long.parseLong(createAt));
        } catch (NumberFormatException e) {
            return Instant.ofEpochMilli(fallbackMillis);
        }
    }
}
