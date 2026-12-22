package io.lumina.agent.channel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lumina.common.core.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FeishuChannel 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FeishuChannelTest {

    static final String APP_ID = "cli_a1b2c3";

    static final String VERIFICATION_TOKEN = "verify-token-0123456789";

    static final String ENCRYPT_KEY = "encrypt-key-0123456789";

    @Mock
    private ChannelHttp http;

    @Mock
    private ChannelTokenStore tokenStore;

    private final ObjectMapper mapper = new ObjectMapper();

    private FeishuChannel channel;

    private JsonNode secrets;

    @BeforeEach
    void setUp() throws Exception {
        channel = new FeishuChannel(http, mapper, tokenStore);
        secrets = mapper.readTree("{\"appId\":\"" + APP_ID + "\",\"appSecret\":\"app-secret-0123456789\","
                + "\"verificationToken\":\"" + VERIFICATION_TOKEN + "\",\"encryptKey\":\"" + ENCRYPT_KEY + "\"}");
        when(http.postJson(anyString(), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"code\":0,\"msg\":\"success\"}"));
    }

    @Test
    void typeAndKeysMatchTheSpiContract() {
        assertThat(channel.type()).isEqualTo("FEISHU");
        assertThat(channel.requiredSecretKeys()).containsExactlyInAnyOrder("appId", "appSecret", "verificationToken");
        assertThat(channel.optionalSecretKeys()).containsExactlyInAnyOrder("encryptKey", "baseUrl");
        assertThat(channel.ack().body()).isEqualTo("{\"code\":0,\"msg\":\"success\"}");
        assertThat(channel.ack().contentType()).isEqualTo(ChannelResponse.JSON);
    }

    @Test
    void urlVerificationEchoesTheChallenge() {
        ChannelCallbackResult result = channel.parse(post(mapper.createObjectNode()
                .put("type", "url_verification").put("challenge", "ajls384kdjx98XX").put("token", VERIFICATION_TOKEN)
                .toString(), Map.of()), secrets);

        assertThat(result).isInstanceOf(ChannelCallbackResult.Challenge.class);
        ChannelResponse response = ((ChannelCallbackResult.Challenge) result).response();
        assertThat(response.contentType()).isEqualTo(ChannelResponse.JSON);
        assertThat(response.body()).contains("\"challenge\":\"ajls384kdjx98XX\"");
    }

    @Test
    void urlVerificationWithWrongTokenIsRejected() {
        assertRejected(channel.parse(post(mapper.createObjectNode().put("type", "url_verification")
                .put("challenge", "x").put("token", "nope").toString(), Map.of()), secrets));
        assertRejected(channel.parse(post(mapper.createObjectNode().put("type", "url_verification")
                .put("token", VERIFICATION_TOKEN).toString(), Map.of()), secrets));
    }

    @Test
    void privateTextMessageIsMapped() {
        ChannelCallbackResult result = channel.parse(post(event("p2p", "{\"text\":\"帮我写周报\"}", null, "user"), Map.of()), secrets);

        assertThat(result).isInstanceOf(ChannelCallbackResult.Messages.class);
        InboundMessage message = ((ChannelCallbackResult.Messages) result).messages().get(0);
        assertThat(message.messageId()).isEqualTo("om_123");
        assertThat(message.platformUserId()).isEqualTo("ou_sender");
        assertThat(message.groupChat()).isFalse();
        assertThat(message.chatId()).isEqualTo("oc_chat");
        assertThat(message.text()).isEqualTo("帮我写周报");
        assertThat(message.replyAddress()).isEqualTo("om_123");
        assertThat(message.receivedAt().toEpochMilli()).isEqualTo(1700000000000L);
    }

    @Test
    void groupMessageRequiresBotMentionAndLosesTheMentionPlaceholder() {
        String mentions = "[{\"key\":\"@_user_1\",\"id\":{\"open_id\":\"ou_bot\"},\"mentioned_type\":\"bot\",\"name\":\"助手\"},"
                + "{\"key\":\"@_user_2\",\"id\":{\"open_id\":\"ou_b\"},\"mentioned_type\":\"user\",\"name\":\"李四\"}]";
        ChannelCallbackResult result = channel.parse(post(event("group", "{\"text\":\"@_user_1 @_user_2 看一下这个\"}", mentions, "user"), Map.of()), secrets);

        InboundMessage message = ((ChannelCallbackResult.Messages) result).messages().get(0);
        assertThat(message.groupChat()).isTrue();
        assertThat(message.text()).isEqualTo("看一下这个");
    }

    @Test
    void groupMessageWithoutBotMentionIsIgnored() {
        String userOnly = "[{\"key\":\"@_user_1\",\"id\":{\"open_id\":\"ou_b\"},\"mentioned_type\":\"user\",\"name\":\"李四\"}]";
        assertIgnored(channel.parse(post(event("group", "{\"text\":\"@_user_1 在吗\"}", userOnly, "user"), Map.of()), secrets));
        assertIgnored(channel.parse(post(event("group", "{\"text\":\"在吗\"}", null, "user"), Map.of()), secrets));
    }

    @Test
    void botMessagesNonTextAndOtherEventsAreIgnored() {
        assertIgnored(channel.parse(post(event("p2p", "{\"text\":\"bot 说\"}", null, "bot"), Map.of()), secrets));
        assertIgnored(channel.parse(post(event("p2p", "{\"image_key\":\"img_x\"}", null, "user", "image",
                "im.message.receive_v1"), Map.of()), secrets));
        assertIgnored(channel.parse(post(event("p2p", "{\"text\":\"x\"}", null, "user", "text", "im.chat.member.bot.added_v1"), Map.of()), secrets));
    }

    @Test
    void messageWithoutUsableTextOrSenderIsIgnored() {
        assertIgnored(channel.parse(post(event("p2p", "{\"text\":\"   \"}", null, "user"), Map.of()), secrets));
        String noSender = event("p2p", "{\"text\":\"hi\"}", null, "user")
                .replaceAll("\"sender_id\":\\{[^}]*\\}", "\"sender_id\":{}");
        assertIgnored(channel.parse(post(noSender, Map.of()), secrets));
        String noMessageId = event("p2p", "{\"text\":\"hi\"}", null, "user").replace("\"message_id\":\"om_123\"", "\"message_id\":\"\"");
        assertIgnored(channel.parse(post(noMessageId, Map.of()), secrets));
        assertIgnored(channel.parse(post(event("p2p", "not json", null, "user"), Map.of()), secrets));
    }

    @Test
    void wrongVerificationTokenOrMalformedBodyIsRejected() {
        assertRejected(channel.parse(post(event("p2p", "{\"text\":\"x\"}", null, "user").replace(VERIFICATION_TOKEN, "bad"), Map.of()), secrets));
        assertRejected(channel.parse(post("not json", Map.of()), secrets));
        assertRejected(channel.parse(post("[1]", Map.of()), secrets));
        assertRejected(channel.parse(new ChannelCallback("GET", Map.of(), Map.of(), new byte[0]), secrets));
    }

    @Test
    void encryptedBodyIsDecryptedWithTheEncryptKey() throws Exception {
        String encrypted = mapper.createObjectNode().put("encrypt", feishuEncrypt(ENCRYPT_KEY,
                event("p2p", "{\"text\":\"加密的消息\"}", null, "user"))).toString();

        ChannelCallbackResult result = channel.parse(post(encrypted, Map.of()), secrets);

        assertThat(result).isInstanceOf(ChannelCallbackResult.Messages.class);
        assertThat(((ChannelCallbackResult.Messages) result).messages().get(0).text()).isEqualTo("加密的消息");
    }

    @Test
    void encryptedBodyNeedsTheEncryptKeyAndValidCiphertext() throws Exception {
        JsonNode withoutKey = secrets.deepCopy();
        ((ObjectNode) withoutKey).remove("encryptKey");
        String encrypted = mapper.createObjectNode().put("encrypt", feishuEncrypt(ENCRYPT_KEY,
                event("p2p", "{\"text\":\"x\"}", null, "user"))).toString();
        assertRejected(channel.parse(post(encrypted, Map.of()), withoutKey));
        assertRejected(channel.parse(post(mapper.createObjectNode().put("encrypt", "!!!not base64!!!").toString(), Map.of()), secrets));
        assertRejected(channel.parse(post(mapper.createObjectNode().put("encrypt", feishuEncrypt("other-key",
                event("p2p", "{\"text\":\"x\"}", null, "user"))).toString(), Map.of()), secrets));
    }

    @Test
    void signatureHeaderIsVerifiedWhenEncryptKeyIsConfigured() throws Exception {
        String body = event("p2p", "{\"text\":\"签名\"}", null, "user");
        String good = ChannelCrypto.sha256Hex("1700000000" + "nonce-1" + ENCRYPT_KEY + body);
        assertThat(channel.parse(post(body, Map.of("x-lark-signature", good, "x-lark-request-timestamp", "1700000000",
                "x-lark-request-nonce", "nonce-1")), secrets)).isInstanceOf(ChannelCallbackResult.Messages.class);
        assertRejected(channel.parse(post(body, Map.of("x-lark-signature", "0".repeat(64))), secrets));
    }

    @Test
    void sendRepliesWithACardQuotingTheMessage() throws Exception {
        when(tokenStore.get(anyString())).thenReturn("tenant-token");

        channel.send(secrets, message("om_123", "oc_chat"), "**回答**");

        ArgumentCaptor<String> url = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, String>> headers = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).postJson(url.capture(), headers.capture(), body.capture());
        assertThat(url.getValue()).isEqualTo(FeishuChannel.DEFAULT_BASE_URL + "/open-apis/im/v1/messages/om_123/reply");
        assertThat(headers.getValue().get("Authorization")).isEqualTo("Bearer tenant-token");
        JsonNode json = mapper.readTree(body.getValue());
        assertThat(json.path("msg_type").asText()).isEqualTo("interactive");
        assertThat(mapper.readTree(json.path("content").asText()).path("elements").get(0)
                .path("text").path("content").asText()).isEqualTo("**回答**");
    }

    @Test
    void sendFallsBackToTheChatWhenReplyIsUnavailable() throws Exception {
        when(tokenStore.get(anyString())).thenReturn("tenant-token");
        when(http.postJson(anyString(), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"code\":230001,\"msg\":\"message recalled\"}"))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"code\":0,\"msg\":\"success\"}"));

        channel.send(secrets, message("om_123", "oc_chat"), "回答");

        ArgumentCaptor<String> url = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http, times(2)).postJson(url.capture(), anyMap(), body.capture());
        assertThat(url.getAllValues().get(1))
                .isEqualTo(FeishuChannel.DEFAULT_BASE_URL + "/open-apis/im/v1/messages?receive_id_type=chat_id");
        JsonNode fallback = mapper.readTree(body.getAllValues().get(1));
        assertThat(fallback.path("receive_id").asText()).isEqualTo("oc_chat");
        assertThat(fallback.path("msg_type").asText()).isEqualTo("text");
    }

    @Test
    void sendReportsFailureWhenBothPathsFail() {
        when(tokenStore.get(anyString())).thenReturn("tenant-token");
        when(http.postJson(anyString(), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"code\":230002,\"msg\":\"bot not in chat\"}"));

        assertThatThrownBy(() -> channel.send(secrets, message("om_123", "oc_chat"), "回答"))
                .isInstanceOf(ChannelSendException.class).hasMessageContaining("230002").hasMessageContaining("按会话发送也失败");
    }

    @Test
    void sendRetriesOnceWhenTheTokenIsInvalidated() {
        when(tokenStore.get(anyString())).thenReturn("stale");
        when(http.postJson(anyString(), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"code\":99991663,\"msg\":\"invalid access token\"}"))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"code\":0,\"msg\":\"success\"}"));

        channel.send(secrets, message("om_123", ""), "回答");

        verify(tokenStore).evict(FeishuChannel.TOKEN_KEY_PREFIX + APP_ID);
        verify(http, times(2)).postJson(anyString(), anyMap(), anyString());
    }

    @Test
    void sendFetchesTheTokenWhenMissing() throws Exception {
        when(tokenStore.get(anyString())).thenReturn(null);
        when(http.postJson(eq(FeishuChannel.DEFAULT_BASE_URL + "/open-apis/auth/v3/tenant_access_token/internal"),
                anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"code\":0,\"tenant_access_token\":\"fresh\",\"expire\":7200}"));
        when(http.postJson(contains("/reply"), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"code\":0,\"msg\":\"success\"}"));

        channel.send(secrets, message("om_123", ""), "回答");

        ArgumentCaptor<String> tokenBody = ArgumentCaptor.forClass(String.class);
        verify(http).postJson(eq(FeishuChannel.DEFAULT_BASE_URL + "/open-apis/auth/v3/tenant_access_token/internal"),
                anyMap(), tokenBody.capture());
        assertThat(mapper.readTree(tokenBody.getValue()).path("app_id").asText()).isEqualTo(APP_ID);
        verify(tokenStore).put(eq(FeishuChannel.TOKEN_KEY_PREFIX + APP_ID), eq("fresh"), any());
    }

    @Test
    void verifyReportsThePlatformOutcome() {
        when(http.postJson(anyString(), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"code\":0,\"tenant_access_token\":\"t\",\"expire\":7200}"));
        assertThat(channel.verify(secrets).verified()).isTrue();

        when(http.postJson(anyString(), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"code\":10014,\"msg\":\"app secret invalid\"}"));
        assertThat(channel.verify(secrets).verified()).isFalse();

        when(http.postJson(anyString(), anyMap(), anyString())).thenReturn(new ChannelHttp.HttpResult(0, ""));
        assertThat(channel.verify(secrets).detail()).contains("无法连接");
    }

    @Test
    void validateSecretsAndBaseUrlAreRestricted() throws Exception {
        assertThat(channel.validateSecrets(secrets)).isEmpty();
        assertThat(channel.validateSecrets(mapper.readTree("{\"appId\":\"a\",\"appSecret\":\"b\",\"verificationToken\":\"v\","
                + "\"baseUrl\":\"https://evil.example.com\"}")))
                .anyMatch(problem -> problem.contains("baseUrl"));
        assertThat(FeishuChannel.isAllowedBaseUrl("https://open.feishu.cn")).isTrue();
        assertThat(FeishuChannel.isAllowedBaseUrl("https://open.larksuite.com/")).isTrue();
        assertThat(FeishuChannel.isAllowedBaseUrl("http://open.feishu.cn")).isFalse();
        assertThat(FeishuChannel.isAllowedBaseUrl("https://open.feishu.cn.evil.com")).isFalse();
    }

    // ==================== helpers ====================

    private static void assertRejected(ChannelCallbackResult result) {
        assertThat(result).isInstanceOf(ChannelCallbackResult.Rejected.class);
        assertThat(((ChannelCallbackResult.Rejected) result).errorCode())
                .isEqualTo(ErrorCode.CHANNEL_CALLBACK_REJECTED);
    }

    private static void assertIgnored(ChannelCallbackResult result) {
        assertThat(result).isInstanceOf(ChannelCallbackResult.Ignored.class);
    }

    private static ChannelCallback post(String body, Map<String, String> headers) {
        return new ChannelCallback("POST", Map.of(), headers, body.getBytes(StandardCharsets.UTF_8));
    }

    private static InboundMessage message(String messageId, String chatId) {
        return new InboundMessage(messageId, "ou_sender", "", chatId, true, "问题",
                java.time.Instant.now(), messageId);
    }

    /** 飞书事件 v2 的 im.message.receive_v1 回调体 */
    private String event(String chatType, String content, String mentions, String senderType) {
        return event(chatType, content, mentions, senderType, "text", "im.message.receive_v1");
    }

    private String event(String chatType, String content, String mentions, String senderType,
                         String messageType, String eventType) {
        ObjectNode root = mapper.createObjectNode();
        root.put("schema", "2.0");
        ObjectNode header = root.putObject("header");
        header.put("event_id", "e-1").put("event_type", eventType).put("create_time", "1700000000000")
                .put("token", VERIFICATION_TOKEN).put("app_id", APP_ID).put("tenant_key", "tk");
        ObjectNode event = root.putObject("event");
        ObjectNode sender = event.putObject("sender");
        sender.put("sender_type", senderType);
        sender.putObject("sender_id").put("union_id", "on_u").put("user_id", "u_1").put("open_id", "ou_sender");
        ObjectNode message = event.putObject("message");
        message.put("message_id", "om_123").put("root_id", "om_1").put("parent_id", "om_1")
                .put("create_time", "1700000000000").put("chat_id", "oc_chat").put("chat_type", chatType)
                .put("message_type", messageType).put("content", content);
        if (mentions != null) {
            try {
                message.set("mentions", mapper.readTree(mentions));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        return root.toString();
    }

    /** 飞书加密（测试用）：key = SHA-256(encryptKey)，IV = key 前 16 字节，AES-256-CBC + PKCS#7 */
    static String feishuEncrypt(String encryptKey, String plain) throws Exception {
        byte[] key = ChannelCrypto.sha256(encryptKey.getBytes(StandardCharsets.UTF_8));
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(Arrays.copyOf(key, 16)));
        return Base64.getEncoder().encodeToString(cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8)));
    }
}
