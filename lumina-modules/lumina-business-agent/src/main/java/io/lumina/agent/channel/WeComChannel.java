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
import org.w3c.dom.Document;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 企业微信自建应用回调适配器
 *
 * <p>接收：GET 是回调地址验证（{@code echostr} 解密后原样返回）；POST 的查询串带
 * {@code msg_signature = sha1(sort(token, timestamp, nonce, encrypt))}，请求体是 XML
 * （{@code <Encrypt>}）或 JSON（{@code encrypt}），解密后是消息 XML。只处理 {@code MsgType=text}。
 *
 * <p>回复：主动调用 {@code message/send}（{@code touser=发送者 userid}；应用内群聊用 {@code chatid}）发 markdown。
 * 应答固定回纯文本 {@code success}（企业微信只认这个）。
 *
 * <p>凭据：{@code corpId, token, aesKey, secret, agentId}。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WeComChannel implements InboundChannel {

    public static final String TYPE = InboundChannelDO.TYPE_WECOM;

    static final String API_BASE = "https://qyapi.weixin.qq.com/cgi-bin/";

    static final String TOKEN_KEY_PREFIX = "lumina:channel:wecom:token:";

    /** 平台 token 失效类错误码：清缓存重取一次 */
    private static final Set<Integer> TOKEN_INVALID = Set.of(40001, 40014, 41001, 42001);

    private static final String NAME = "企业微信";

    private static final Set<String> REQUIRED = Set.of("corpId", "token", "aesKey", "secret", "agentId");

    private static final Set<String> OPTIONAL = Set.of();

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
        String aesKey = ChannelSupport.secret(secrets, "aesKey");
        if (aesKey != null) {
            try {
                ChannelCrypto.weComAesKey(aesKey);
            } catch (IllegalArgumentException e) {
                problems.add(NAME + " aesKey 应为 43 位的 EncodingAESKey");
            }
        }
        String agentId = ChannelSupport.secret(secrets, "agentId");
        if (agentId != null && !agentId.chars().allMatch(Character::isDigit)) {
            problems.add(NAME + " agentId 应为应用的数字 AgentId");
        }
        return problems;
    }

    @Override
    public ChannelCallbackResult parse(ChannelCallback callback, JsonNode secrets) {
        String token = ChannelSupport.secret(secrets, "token");
        String corpId = ChannelSupport.secret(secrets, "corpId");
        String aesKeyText = ChannelSupport.secret(secrets, "aesKey");
        byte[] aesKey;
        try {
            aesKey = aesKeyText == null ? null : ChannelCrypto.weComAesKey(aesKeyText);
        } catch (IllegalArgumentException e) {
            aesKey = null;
        }
        String signature = callback.query("msg_signature");
        String timestamp = callback.query("timestamp");
        String nonce = callback.query("nonce");
        if (token == null || corpId == null || aesKey == null) {
            return rejected("通道凭据不完整");
        }
        String cipher;
        if (callback.isGet()) {
            cipher = callback.query("echostr");
        } else if (callback.isPost()) {
            cipher = extractEncrypt(callback.bodyText());
        } else {
            return rejected("只接受 GET / POST");
        }
        if (signature == null || timestamp == null || nonce == null || cipher == null) {
            return rejected("缺少签名参数或密文");
        }
        if (!ChannelCrypto.constantTimeEquals(ChannelCrypto.sha1HexSorted(token, timestamp, nonce, cipher), signature)) {
            log.warn("企业微信回调签名校验失败");
            return rejected("签名不匹配");
        }
        String plain;
        try {
            plain = ChannelCrypto.weComDecryptMessage(aesKey, cipher, corpId);
        } catch (IllegalArgumentException e) {
            return rejected(e.getMessage());
        }
        if (callback.isGet()) {
            // 地址验证：解密后的明文就是平台要求的应答
            return new ChannelCallbackResult.Challenge(ChannelResponse.text(plain));
        }
        Document document;
        try {
            document = ChannelXml.parse(plain);
        } catch (IllegalArgumentException e) {
            return rejected("解密后的报文不是合法 XML");
        }
        String msgType = ChannelXml.text(document, "MsgType");
        if (!"text".equals(msgType)) {
            return new ChannelCallbackResult.Ignored("不支持的企业微信消息类型: " + msgType);
        }
        String content = ChannelXml.text(document, "Content");
        String from = ChannelXml.text(document, "FromUserName");
        String messageId = ChannelXml.text(document, "MsgId");
        if (!StringUtils.hasText(content) || !StringUtils.hasText(from) || !StringUtils.hasText(messageId)) {
            return new ChannelCallbackResult.Ignored("消息缺少可识别的发送者或正文为空");
        }
        String chatId = ChannelXml.text(document, "ChatId");
        boolean group = StringUtils.hasText(chatId);
        InboundMessage message = new InboundMessage(messageId, from, from, group ? chatId : "",
                group, content.trim(), parseCreateTime(ChannelXml.text(document, "CreateTime")),
                group ? chatId : from);
        return new ChannelCallbackResult.Messages(List.of(message));
    }

    @Override
    public ChannelResponse ack() {
        return ChannelResponse.text("success");
    }

    @Override
    public void send(JsonNode secrets, InboundMessage message, String text) {
        String agentId = ChannelSupport.secret(secrets, "agentId");
        String accessToken = accessToken(secrets);
        ChannelHttp.HttpResult result = http.postJson(API_BASE + "message/send?access_token=" + ChannelHttp.encode(accessToken),
                Map.of(), sendBody(message, agentId, text).toString());
        JsonNode node = readQuietly(result.body());
        int errcode = node.path("errcode").asInt(-1);
        if (TOKEN_INVALID.contains(errcode)) {
            // token 被平台提前作废：清缓存重取一次
            tokenStore.evict(tokenKey(secrets));
            accessToken = accessToken(secrets);
            result = http.postJson(API_BASE + "message/send?access_token=" + ChannelHttp.encode(accessToken),
                    Map.of(), sendBody(message, agentId, text).toString());
            node = readQuietly(result.body());
            errcode = node.path("errcode").asInt(-1);
        }
        if (result.isSuccess() && errcode == 0) {
            return;
        }
        throw new ChannelSendException("企业微信回复失败: http=" + result.status() + ", errcode=" + errcode
                + ", errmsg=" + node.path("errmsg").asText(""));
    }

    @Override
    public ChannelVerifyResult verify(JsonNode secrets) {
        String corpId = ChannelSupport.secret(secrets, "corpId");
        String secret = ChannelSupport.secret(secrets, "secret");
        ChannelHttp.HttpResult result = http.get(API_BASE + "gettoken?corpid=" + ChannelHttp.encode(corpId)
                + "&corpsecret=" + ChannelHttp.encode(secret));
        if (result.status() == 0) {
            return ChannelVerifyResult.fail("无法连接企业微信 API（网络超时或被拦截）");
        }
        JsonNode node = readQuietly(result.body());
        String accessToken = node.path("access_token").asText(null);
        if (result.isSuccess() && node.path("errcode").asInt(-1) == 0 && accessToken != null && !accessToken.isEmpty()) {
            return ChannelVerifyResult.ok("已获取 access_token，有效期 " + node.path("expires_in").asLong(0) + " 秒");
        }
        return ChannelVerifyResult.fail("企业微信返回: errcode=" + node.path("errcode").asInt(-1) + ", errmsg="
                + node.path("errmsg").asText("") + "（http " + result.status() + "）");
    }

    @Override
    public int maxMessageChars() {
        return 1200;
    }

    /**
     * 取 access_token：先查共享缓存，未命中再向平台换取并缓存（提前 5 分钟过期）
     */
    private String accessToken(JsonNode secrets) {
        String key = tokenKey(secrets);
        String cached = tokenStore.get(key);
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        ChannelHttp.HttpResult result = http.get(API_BASE + "gettoken?corpid="
                + ChannelHttp.encode(ChannelSupport.secret(secrets, "corpId"))
                + "&corpsecret=" + ChannelHttp.encode(ChannelSupport.secret(secrets, "secret")));
        if (result.status() == 0) {
            throw new ChannelSendException("无法连接企业微信 API（网络超时或被拦截）");
        }
        JsonNode node = readQuietly(result.body());
        String accessToken = node.path("access_token").asText(null);
        if (!result.isSuccess() || node.path("errcode").asInt(-1) != 0 || accessToken == null || accessToken.isEmpty()) {
            throw new ChannelSendException("获取企业微信 access_token 失败: errcode=" + node.path("errcode").asInt(-1)
                    + ", errmsg=" + node.path("errmsg").asText(""));
        }
        long ttlSeconds = node.path("expires_in").asLong(7200L) - TOKEN_SAFETY.getSeconds();
        tokenStore.put(key, accessToken, ttlSeconds < TOKEN_MIN_TTL.getSeconds() ? TOKEN_MIN_TTL : Duration.ofSeconds(ttlSeconds));
        return accessToken;
    }

    /** 缓存键里不放凭据明文：用 corpId + secret 的摘要 */
    static String tokenKey(JsonNode secrets) {
        return TOKEN_KEY_PREFIX + ChannelCrypto.sha256Hex(
                ChannelSupport.secret(secrets, "corpId") + "\n" + ChannelSupport.secret(secrets, "secret"));
    }

    private ObjectNode sendBody(InboundMessage message, String agentId, String text) {
        ObjectNode body = objectMapper.createObjectNode();
        if (message.groupChat()) {
            body.put("chatid", message.replyAddress());
        } else {
            body.put("touser", message.replyAddress());
        }
        body.put("msgtype", "markdown");
        try {
            body.put("agentid", Long.parseLong(agentId == null ? "" : agentId));
        } catch (NumberFormatException e) {
            throw new ChannelSendException("企业微信 agentId 配置非法");
        }
        body.putObject("markdown").put("content", text);
        return body;
    }

    /** 请求体是 XML（{@code <Encrypt>}）或 JSON（{@code encrypt}），按首字符区分 */
    String extractEncrypt(String body) {
        String trimmed = body == null ? "" : body.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.charAt(0) == '{') {
            try {
                JsonNode node = objectMapper.readTree(trimmed);
                String encrypt = node.path("encrypt").asText(null);
                return encrypt != null && !encrypt.isBlank() ? encrypt.trim() : null;
            } catch (Exception e) {
                return null;
            }
        }
        if (trimmed.charAt(0) == '<') {
            try {
                String encrypt = ChannelXml.text(ChannelXml.parse(trimmed), "Encrypt");
                return encrypt != null && !encrypt.isBlank() ? encrypt : null;
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return null;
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

    /** CreateTime 是秒级时间戳；缺失或非法时按当前时间 */
    private static Instant parseCreateTime(String createTime) {
        try {
            return createTime == null ? Instant.now() : Instant.ofEpochSecond(Long.parseLong(createTime));
        } catch (NumberFormatException e) {
            return Instant.now();
        }
    }
}
