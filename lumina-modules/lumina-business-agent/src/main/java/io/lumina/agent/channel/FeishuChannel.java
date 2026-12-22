package io.lumina.agent.channel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.common.core.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 飞书（Lark）事件订阅适配器
 *
 * <p>接收：事件 v2 {@code im.message.receive_v1}。配置了 Encrypt Key 时回调体是 {@code {"encrypt": ...}}
 * （AES-256-CBC，密钥 = SHA-256(encryptKey)）。请求头 {@code X-Lark-Signature}（存在时）= sha256(timestamp +
 * nonce + encryptKey + body)。URL 验证请求 {@code type=url_verification} 需回 {@code {"challenge": ...}}。
 * 群聊里只有 @ 机器人 的消息才处理（{@code mentions} 里有 {@code mentioned_type=bot}）。
 *
 * <p>回复：先按 {@code message_id} 回复（回复卡片，带引用）；不可回复时（消息已撤回等）退回按 {@code chat_id}
 * 发送到会话。应答固定回 {@code {"code":0,"msg":"success"}}，事件须在 3 秒内应答。
 *
 * <p>凭据：{@code appId, appSecret, verificationToken}（必填），{@code encryptKey, baseUrl}（选填，
 * baseUrl 只接受 open.feishu.cn / open.larksuite.com）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FeishuChannel implements InboundChannel {

    public static final String TYPE = InboundChannelDO.TYPE_FEISHU;

    static final String DEFAULT_BASE_URL = "https://open.feishu.cn";

    static final Set<String> ALLOWED_HOSTS = Set.of("open.feishu.cn", "open.larksuite.com");

    static final String TOKEN_KEY_PREFIX = "lumina:channel:feishu:token:";

    /** 平台 token 失效类错误码：清缓存重取一次 */
    private static final Set<Integer> TOKEN_INVALID = Set.of(99991661, 99991663, 99991664, 99991668);

    private static final String NAME = "飞书";

    private static final Set<String> REQUIRED = Set.of("appId", "appSecret", "verificationToken");

    private static final Set<String> OPTIONAL = Set.of("encryptKey", "baseUrl");

    private static final Pattern MENTION = Pattern.compile("@_user_\\d+");

    private static final Duration TOKEN_MIN_TTL = Duration.ofSeconds(60);

    private static final Duration TOKEN_SAFETY = Duration.ofSeconds(300);

    private final ChannelHttp http;

    private final ObjectMapper objectMapper;

    private final ChannelTokenStore tokenStore;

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
        String baseUrl = ChannelSupport.secret(secrets, "baseUrl");
        if (baseUrl != null && !isAllowedBaseUrl(baseUrl)) {
            problems.add(NAME + " baseUrl 只支持 https://open.feishu.cn 或 https://open.larksuite.com");
        }
        return problems;
    }

    @Override
    public ChannelCallbackResult parse(ChannelCallback callback, JsonNode secrets) {
        if (!callback.isPost()) {
            return rejected("只接受 POST");
        }
        String verificationToken = ChannelSupport.secret(secrets, "verificationToken");
        String encryptKey = ChannelSupport.secret(secrets, "encryptKey");
        String rawBody = callback.bodyText();
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (Exception e) {
            return rejected("报文不是合法的 JSON");
        }
        if (root == null || !root.isObject()) {
            return rejected("报文不是 JSON 对象");
        }
        if (root.hasNonNull("encrypt")) {
            if (encryptKey == null) {
                log.warn("飞书回调带加密体，但通道未配置 encryptKey");
                return rejected("通道未配置 encryptKey");
            }
            try {
                root = objectMapper.readTree(ChannelCrypto.feishuDecrypt(encryptKey, root.get("encrypt").asText()));
            } catch (IllegalArgumentException e) {
                return rejected("解密失败");
            } catch (Exception e) {
                return rejected("解密后的报文不是合法的 JSON");
            }
            if (root == null || !root.isObject()) {
                return rejected("解密后的报文不是 JSON 对象");
            }
        }
        // 校验之后的内容都来自已验签的报文；token 在事件体顶层（URL 验证）或 header 里（事件推送）
        String token = firstNonBlank(root, "token");
        if (token == null) {
            token = firstNonBlank(root.path("header"), "token");
        }
        if (verificationToken == null || !ChannelCrypto.constantTimeEquals(verificationToken, token)) {
            log.warn("飞书回调 verification token 校验失败");
            return rejected("verification token 不匹配");
        }
        String signature = callback.header("X-Lark-Signature");
        String timestamp = callback.header("X-Lark-Request-Timestamp");
        String nonce = callback.header("X-Lark-Request-Nonce");
        if (signature != null && encryptKey != null) {
            if (!ChannelCrypto.constantTimeEquals(sha256Of(timestamp, nonce, encryptKey, rawBody), signature)) {
                log.warn("飞书回调签名校验失败");
                return rejected("签名不匹配");
            }
        }
        if ("url_verification".equals(root.path("type").asText(""))) {
            JsonNode challenge = root.get("challenge");
            if (challenge == null) {
                return rejected("URL 验证缺少 challenge");
            }
            ObjectNode body = objectMapper.createObjectNode();
            body.set("challenge", challenge);
            return new ChannelCallbackResult.Challenge(ChannelResponse.json(body.toString()));
        }
        JsonNode header = root.path("header");
        if (!"im.message.receive_v1".equals(header.path("event_type").asText(""))) {
            return new ChannelCallbackResult.Ignored("不支持的飞书事件: " + header.path("event_type").asText(""));
        }
        JsonNode event = root.path("event");
        if (!"user".equals(event.path("sender").path("sender_type").asText(""))) {
            return new ChannelCallbackResult.Ignored("非用户消息");
        }
        JsonNode message = event.path("message");
        if (!"text".equals(message.path("message_type").asText(""))) {
            return new ChannelCallbackResult.Ignored("不支持的飞书消息类型: " + message.path("message_type").asText(""));
        }
        boolean group = "group".equals(message.path("chat_type").asText(""));
        JsonNode mentions = message.path("mentions");
        if (group && !mentionsBot(mentions)) {
            return new ChannelCallbackResult.Ignored("群聊消息未 @ 机器人");
        }
        String text;
        try {
            text = MENTION.matcher(objectMapper.readTree(message.path("content").asText("{}"))
                    .path("text").asText("")).replaceAll("").trim();
        } catch (Exception e) {
            return new ChannelCallbackResult.Ignored("消息正文不是合法的 JSON");
        }
        JsonNode senderId = event.path("sender").path("sender_id");
        String userId = firstNonBlank(senderId, "open_id", "user_id", "union_id");
        String messageId = ChannelSupport.nonBlank(message, "message_id");
        if (text.isEmpty() || userId == null || messageId == null) {
            return new ChannelCallbackResult.Ignored("消息缺少可识别的发送者或正文为空");
        }
        InboundMessage inbound = new InboundMessage(messageId, userId, "", message.path("chat_id").asText(""),
                group, text, parseCreateTime(message.path("create_time").asText(null)), messageId);
        return new ChannelCallbackResult.Messages(List.of(inbound));
    }

    @Override
    public ChannelResponse ack() {
        return ChannelResponse.json("{\"code\":0,\"msg\":\"success\"}");
    }

    @Override
    public void send(JsonNode secrets, InboundMessage message, String text) {
        String baseUrl = baseUrl(secrets);
        String token = tenantAccessToken(secrets);
        ChannelHttp.HttpResult result = post(baseUrl + "/open-apis/im/v1/messages/" + ChannelHttp.encode(message.replyAddress())
                + "/reply", token, replyBody(text));
        JsonNode node = readQuietly(result.body());
        int code = node.path("code").asInt(-1);
        if (TOKEN_INVALID.contains(code)) {
            // token 被平台提前作废：清缓存重取一次
            tokenStore.evict(TOKEN_KEY_PREFIX + ChannelSupport.secret(secrets, "appId"));
            token = tenantAccessToken(secrets);
            result = post(baseUrl + "/open-apis/im/v1/messages/" + ChannelHttp.encode(message.replyAddress())
                    + "/reply", token, replyBody(text));
            node = readQuietly(result.body());
            code = node.path("code").asInt(-1);
        }
        if (result.isSuccess() && code == 0) {
            return;
        }
        String firstFailure = describe("reply", result, node);
        // 回复不可用（消息已撤回 / 超出可回复时限等）：退回按会话发送
        if (StringUtils.hasText(message.chatId())) {
            ObjectNode fallback = objectMapper.createObjectNode();
            fallback.put("receive_id", message.chatId());
            fallback.put("msg_type", "text");
            fallback.put("content", textContent(text));
            ChannelHttp.HttpResult second = post(baseUrl + "/open-apis/im/v1/messages?receive_id_type=chat_id", token,
                    fallback.toString());
            JsonNode secondNode = readQuietly(second.body());
            if (second.isSuccess() && secondNode.path("code").asInt(-1) == 0) {
                log.info("飞书 reply 不可用，已改为按会话发送: messageId={}, reason={}", message.messageId(), firstFailure);
                return;
            }
            throw new ChannelSendException("飞书回复失败: " + firstFailure + "；按会话发送也失败: "
                    + describe("send", second, secondNode));
        }
        throw new ChannelSendException("飞书回复失败: " + firstFailure);
    }

    @Override
    public ChannelVerifyResult verify(JsonNode secrets) {
        ChannelHttp.HttpResult result = http.postJson(baseUrl(secrets) + "/open-apis/auth/v3/tenant_access_token/internal",
                Map.of(), tokenBody(secrets).toString());
        if (result.status() == 0) {
            return ChannelVerifyResult.fail("无法连接飞书开放平台（网络超时或被拦截）");
        }
        JsonNode node = readQuietly(result.body());
        String token = node.path("tenant_access_token").asText(null);
        if (result.isSuccess() && node.path("code").asInt(-1) == 0 && token != null && !token.isEmpty()) {
            return ChannelVerifyResult.ok("已获取 tenant_access_token，有效期 " + node.path("expire").asLong(0) + " 秒");
        }
        return ChannelVerifyResult.fail("飞书返回: code=" + node.path("code").asInt(-1) + ", msg="
                + node.path("msg").asText("") + "（http " + result.status() + "）");
    }

    @Override
    public int maxMessageChars() {
        return 3000;
    }

    private ChannelHttp.HttpResult post(String url, String token, String json) {
        return http.postJson(url, Map.of("Authorization", "Bearer " + token), json);
    }

    /**
     * 取 tenant_access_token：先查共享缓存，未命中再向平台换取并缓存（提前 5 分钟过期）
     */
    private String tenantAccessToken(JsonNode secrets) {
        String key = TOKEN_KEY_PREFIX + ChannelSupport.secret(secrets, "appId");
        String cached = tokenStore.get(key);
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        ChannelHttp.HttpResult result = http.postJson(
                baseUrl(secrets) + "/open-apis/auth/v3/tenant_access_token/internal", Map.of(), tokenBody(secrets).toString());
        if (result.status() == 0) {
            throw new ChannelSendException("无法连接飞书开放平台（网络超时或被拦截）");
        }
        JsonNode node = readQuietly(result.body());
        String token = node.path("tenant_access_token").asText(null);
        if (!result.isSuccess() || node.path("code").asInt(-1) != 0 || token == null || token.isEmpty()) {
            throw new ChannelSendException("获取飞书 tenant_access_token 失败: code=" + node.path("code").asInt(-1)
                    + ", msg=" + node.path("msg").asText(""));
        }
        long ttlSeconds = node.path("expire").asLong(7200L) - TOKEN_SAFETY.getSeconds();
        tokenStore.put(key, token, ttlSeconds < TOKEN_MIN_TTL.getSeconds() ? TOKEN_MIN_TTL : Duration.ofSeconds(ttlSeconds));
        return token;
    }

    private ObjectNode tokenBody(JsonNode secrets) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("app_id", ChannelSupport.secret(secrets, "appId"));
        body.put("app_secret", ChannelSupport.secret(secrets, "appSecret"));
        return body;
    }

    /** 回复用 interactive 卡片：lark_md 渲染 Agent 输出的 Markdown */
    private String replyBody(String text) {
        ObjectNode card = objectMapper.createObjectNode();
        card.putObject("config").put("wide_screen_mode", true);
        ObjectNode element = card.putArray("elements").addObject();
        element.put("tag", "div");
        element.putObject("text").put("tag", "lark_md").put("content", text);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("msg_type", "interactive");
        body.put("content", card.toString());
        return body.toString();
    }

    private String textContent(String text) {
        ObjectNode content = objectMapper.createObjectNode();
        content.put("text", text);
        return content.toString();
    }

    private static String baseUrl(JsonNode secrets) {
        String baseUrl = ChannelSupport.secret(secrets, "baseUrl");
        if (baseUrl == null) {
            return DEFAULT_BASE_URL;
        }
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return isAllowedBaseUrl(trimmed) ? trimmed : DEFAULT_BASE_URL;
    }

    static boolean isAllowedBaseUrl(String baseUrl) {
        try {
            URI uri = URI.create(baseUrl);
            String host = uri.getHost();
            return "https".equalsIgnoreCase(uri.getScheme()) && host != null
                    && ALLOWED_HOSTS.contains(host.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean mentionsBot(JsonNode mentions) {
        if (mentions == null || !mentions.isArray()) {
            return false;
        }
        for (JsonNode mention : mentions) {
            if ("bot".equals(mention.path("mentioned_type").asText(""))) {
                return true;
            }
        }
        return false;
    }

    private static String sha256Of(String timestamp, String nonce, String encryptKey, String body) {
        return ChannelCrypto.sha256Hex((timestamp == null ? "" : timestamp) + (nonce == null ? "" : nonce)
                + encryptKey + body);
    }

    private static String describe(String action, ChannelHttp.HttpResult result, JsonNode node) {
        return action + " http=" + result.status() + ", code=" + node.path("code").asInt(-1)
                + ", msg=" + node.path("msg").asText("");
    }

    private JsonNode readQuietly(String body) {
        try {
            JsonNode node = objectMapper.readTree(body == null ? "" : body);
            return node == null ? objectMapper.createObjectNode() : node;
        } catch (Exception e) {
            return objectMapper.createObjectNode();
        }
    }

    private static ChannelCallbackResult.Rejected rejected(String reason) {
        return new ChannelCallbackResult.Rejected(ErrorCode.CHANNEL_CALLBACK_REJECTED, reason);
    }

    /** 依次取对象上的字符串字段，返回第一个非空白的 */
    private static String firstNonBlank(JsonNode parent, String... fields) {
        for (String field : fields) {
            String value = ChannelSupport.nonBlank(parent, field);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /** create_time 是毫秒字符串；缺失或非法时按当前时间 */
    private static Instant parseCreateTime(String createTime) {
        try {
            return createTime == null ? Instant.now() : Instant.ofEpochMilli(Long.parseLong(createTime));
        } catch (NumberFormatException e) {
            return Instant.now();
        }
    }
}
