package io.lumina.agent.channel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.common.core.ErrorCode;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DingTalkChannel 单元测试
 *
 * <p>固定住验签闸门（时间窗、签名、缺头）、过滤规则（群聊必须 @ 机器人、只处理文本）、
 * 回复地址域名白名单与平台错误码处理。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DingTalkChannelTest {

    static final String APP_SECRET = "sec_0123456789abcdefghijklmnopqrstuv";

    static final String WEBHOOK = "https://oapi.dingtalk.com/robot/sendBySession?session=abc";

    @Mock
    private ChannelHttp http;

    private final ObjectMapper mapper = new ObjectMapper();

    private DingTalkChannel channel;

    private JsonNode secrets;

    @BeforeEach
    void setUp() throws Exception {
        channel = new DingTalkChannel(http, mapper);
        secrets = mapper.readTree("{\"appSecret\":\"" + APP_SECRET + "\",\"appKey\":\"ding123\"}");
    }

    @Test
    void typeAndKeysMatchTheSpiContract() {
        assertThat(channel.type()).isEqualTo(InboundChannelDO.TYPE_DINGTALK);
        assertThat(channel.requiredSecretKeys()).containsExactly("appSecret");
        assertThat(channel.optionalSecretKeys()).containsExactly("appKey");
        assertThat(channel.ack().status()).isEqualTo(200);
        assertThat(channel.ack().body()).isEmpty();
    }

    @Test
    void validSignatureYieldsTheUserMessage() {
        ChannelCallbackResult result = channel.parse(signed(body("1", true), nowMillis()), secrets);

        assertThat(result).isInstanceOf(ChannelCallbackResult.Messages.class);
        InboundMessage message = ((ChannelCallbackResult.Messages) result).messages().get(0);
        assertThat(message.messageId()).isEqualTo("msg-1");
        assertThat(message.platformUserId()).isEqualTo("staff-1");
        assertThat(message.platformUserName()).isEqualTo("张三");
        assertThat(message.chatId()).isEqualTo("cid-1");
        assertThat(message.groupChat()).isFalse();
        assertThat(message.text()).isEqualTo("你好，帮我查一下昨天的订单");
        assertThat(message.replyAddress()).isEqualTo(WEBHOOK);
        assertThat(message.receivedAt()).isEqualTo(Instant.ofEpochMilli(1700000000000L));
    }

    @Test
    void urlEncodedSignatureIsAlsoAccepted() {
        String timestamp = nowMillis();
        String raw = sign(APP_SECRET, timestamp);
        // 钉钉文档要求签名再做 urlEncode：+ / = 编码后的形式也必须通过
        String encoded = java.net.URLEncoder.encode(raw, StandardCharsets.UTF_8);
        ChannelCallbackResult result = channel.parse(signed(body("1", true), timestamp, encoded), secrets);

        assertThat(result).isInstanceOf(ChannelCallbackResult.Messages.class);
    }

    @Test
    void staleOrFutureTimestampIsRejectedBeforeAnythingElse() {
        String stale = String.valueOf(System.currentTimeMillis() - java.time.Duration.ofHours(2).toMillis());
        assertRejected(channel.parse(signed(body("1", true), stale, sign(APP_SECRET, stale)), secrets));

        String future = String.valueOf(System.currentTimeMillis() + java.time.Duration.ofHours(2).toMillis());
        assertRejected(channel.parse(signed(body("1", true), future, sign(APP_SECRET, future)), secrets));
    }

    @Test
    void wrongSecretOrGarbledTimestampIsRejected() {
        String timestamp = nowMillis();
        assertRejected(channel.parse(signed(body("1", true), timestamp, sign("another-secret-0123456789", timestamp)), secrets));
        assertRejected(channel.parse(signed(body("1", true), "not-a-number", sign(APP_SECRET, "not-a-number")), secrets));

        Map<String, String> headersOnlyTimestamp = Map.of("timestamp", timestamp);
        assertRejected(channel.parse(new ChannelCallback("POST", Map.of(), headersOnlyTimestamp,
                body("1", true).getBytes(StandardCharsets.UTF_8)), secrets));
    }

    @Test
    void missingChannelSecretRejectsEverything() throws Exception {
        JsonNode empty = mapper.readTree("{}");
        String timestamp = nowMillis();
        assertRejected(channel.parse(signed(body("1", true), timestamp, sign(APP_SECRET, timestamp)), empty));
    }

    @Test
    void nonPostAndMalformedBodyAreRejected() {
        assertRejected(channel.parse(new ChannelCallback("GET", Map.of(), Map.of(), new byte[0]), secrets));
        String timestamp = nowMillis();
        assertRejected(channel.parse(signed("not json", timestamp), secrets));
        assertRejected(channel.parse(signed("[1,2]", timestamp), secrets));
    }

    @Test
    void nonTextMessagesAndGroupMessagesWithoutMentionAreIgnored() throws Exception {
        String timestamp = nowMillis();
        String picture = body("1", true).replaceFirst(java.util.regex.Pattern.quote("\"msgtype\":\"text\""),
                "\"msgtype\":\"picture\"")
                .replace("{\"content\":\"你好，帮我查一下昨天的订单\"}", "{\"downloadCode\":\"abc\"}");
        assertThat(channel.parse(signed(picture, timestamp), secrets)).isInstanceOf(ChannelCallbackResult.Ignored.class);
        assertThat(channel.parse(signed(body("2", false), timestamp), secrets)).isInstanceOf(ChannelCallbackResult.Ignored.class);
    }

    @Test
    void groupMessageMentioningTheRobotIsDeliveredAsGroupChat() {
        ChannelCallbackResult result = channel.parse(signed(body("2", true), nowMillis()), secrets);

        InboundMessage message = ((ChannelCallbackResult.Messages) result).messages().get(0);
        assertThat(message.groupChat()).isTrue();
    }

    @Test
    void messageWithoutSenderOrMessageIdIsIgnored() throws Exception {
        String timestamp = nowMillis();
        String anonymous = body("1", true).replace("\"senderStaffId\":\"staff-1\"", "\"senderStaffId\":\"\"")
                .replace("\"senderId\":\"sid-1\"", "\"senderId\":\"\"");
        assertThat(channel.parse(signed(anonymous, timestamp), secrets)).isInstanceOf(ChannelCallbackResult.Ignored.class);

        String noMessageId = body("1", true).replace("\"msgId\":\"msg-1\"", "\"msgId\":\"\"");
        assertThat(channel.parse(signed(noMessageId, timestamp), secrets)).isInstanceOf(ChannelCallbackResult.Ignored.class);
    }

    @Test
    void sendPostsMarkdownToTheSessionWebhook() throws Exception {
        when(http.postJson(eq(WEBHOOK), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"errcode\":0,\"errmsg\":\"ok\"}"));

        channel.send(secrets, message(WEBHOOK), "**回答**");

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).postJson(eq(WEBHOOK), anyMap(), body.capture());
        JsonNode json = mapper.readTree(body.getValue());
        assertThat(json.path("msgtype").asText()).isEqualTo("markdown");
        assertThat(json.path("markdown").path("text").asText()).isEqualTo("**回答**");
        assertThat(json.path("markdown").path("title").asText()).isNotEmpty();
    }

    @Test
    void sendRefusesAddressesOutsideDingTalk() {
        assertThatThrownBy(() -> channel.send(secrets, message("https://evil.example.com/robot/send"), "x"))
                .isInstanceOf(ChannelSendException.class).hasMessageContaining("平台域名");
        assertThatThrownBy(() -> channel.send(secrets, message("http://oapi.dingtalk.com/robot/send"), "x"))
                .isInstanceOf(ChannelSendException.class).hasMessageContaining("平台域名");
        assertThatThrownBy(() -> channel.send(secrets, message("not a url"), "x"))
                .isInstanceOf(ChannelSendException.class);
        verify(http, never()).postJson(anyString(), anyMap(), anyString());
    }

    @Test
    void sendSurfacesPlatformErrors() {
        when(http.postJson(eq(WEBHOOK), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"errcode\":310000,\"errmsg\":\"keywords not in content\"}"));
        assertThatThrownBy(() -> channel.send(secrets, message(WEBHOOK), "x"))
                .isInstanceOf(ChannelSendException.class).hasMessageContaining("310000");

        when(http.postJson(eq(WEBHOOK), anyMap(), anyString())).thenReturn(new ChannelHttp.HttpResult(0, ""));
        assertThatThrownBy(() -> channel.send(secrets, message(WEBHOOK), "x"))
                .isInstanceOf(ChannelSendException.class).hasMessageContaining("http=0");
    }

    @Test
    void verifyWithoutAppKeySkipsThePlatformCall() {
        JsonNode appSecretOnly = secrets.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) appSecretOnly).remove("appKey");

        ChannelVerifyResult result = channel.verify(appSecretOnly);

        assertThat(result.verified()).isTrue();
        assertThat(result.detail()).contains("未调用");
        verify(http, never()).postJson(anyString(), anyMap(), anyString());
    }

    @Test
    void verifyReportsPlatformOutcome() throws Exception {
        when(http.postJson(eq(DingTalkChannel.ACCESS_TOKEN_URL), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"expireIn\":7200,\"accessToken\":\"at-123\"}"))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"code\":\"invalidAuthentication\",\"message\":\"AppKey错误\"}"))
                .thenReturn(new ChannelHttp.HttpResult(0, ""));

        ChannelVerifyResult ok = channel.verify(secrets);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).postJson(eq(DingTalkChannel.ACCESS_TOKEN_URL), anyMap(), body.capture());
        assertThat(mapper.readTree(body.getValue()).path("appKey").asText()).isEqualTo("ding123");
        assertThat(ok.verified()).isTrue();
        assertThat(ok.detail()).contains("7200").doesNotContain(APP_SECRET).doesNotContain("at-123");

        ChannelVerifyResult bad = channel.verify(secrets);
        assertThat(bad.verified()).isFalse();
        assertThat(bad.detail()).contains("invalidAuthentication");

        assertThat(channel.verify(secrets).verified()).isFalse();
    }

    @Test
    void validateSecretsFlagsMissingUnknownAndMalformedKeys() throws Exception {
        assertThat(channel.validateSecrets(secrets)).isEmpty();
        assertThat(channel.validateSecrets(mapper.readTree("{}")))
                .anyMatch(problem -> problem.contains("缺少 appSecret"));
        assertThat(channel.validateSecrets(mapper.readTree("{\"appSecret\":\"" + APP_SECRET + "\",\"appSecrett\":\"x\"}")))
                .anyMatch(problem -> problem.contains("appSecrett"));
        assertThat(channel.validateSecrets(mapper.readTree("{\"appSecret\":\"short\"}")))
                .anyMatch(problem -> problem.contains("appSecret 长度"));
        assertThat(channel.validateSecrets(mapper.readTree("{\"appSecret\":\"" + APP_SECRET + "\",\"appKey\":123}")))
                .anyMatch(problem -> problem.contains("必须是字符串"));
        assertThat(channel.validateSecrets(null)).isNotEmpty();
    }

    // ==================== helpers ====================

    private static void assertRejected(ChannelCallbackResult result) {
        assertThat(result).isInstanceOf(ChannelCallbackResult.Rejected.class);
        assertThat(((ChannelCallbackResult.Rejected) result).errorCode())
                .isEqualTo(ErrorCode.CHANNEL_CALLBACK_REJECTED);
    }

    private static InboundMessage message(String replyAddress) {
        return new InboundMessage("msg-1", "staff-1", "张三", "cid-1", false, "问题", Instant.now(), replyAddress);
    }

    private static String nowMillis() {
        return String.valueOf(System.currentTimeMillis());
    }

    private static ChannelCallback signed(String body, String timestamp) {
        return signed(body, timestamp, sign(APP_SECRET, timestamp));
    }

    private static ChannelCallback signed(String body, String timestamp, String sign) {
        return new ChannelCallback("POST", Map.of(), Map.of("timestamp", timestamp, "sign", sign),
                body.getBytes(StandardCharsets.UTF_8));
    }

    static String sign(String secret, String timestamp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal((timestamp + "\n" + secret).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String body(String conversationType, boolean inAtList) {
        return "{\"conversationId\":\"cid-1\",\"conversationType\":\"" + conversationType + "\","
                + "\"msgId\":\"msg-1\",\"senderNick\":\"张三\",\"isAdmin\":true,"
                + "\"senderStaffId\":\"staff-1\",\"senderId\":\"sid-1\",\"conversationTitle\":\"群\","
                + "\"isInAtList\":" + inAtList + ",\"sessionWebhook\":\"" + WEBHOOK + "\","
                + "\"robotCode\":\"ding123\",\"msgtype\":\"text\","
                + "\"text\":{\"content\":\"你好，帮我查一下昨天的订单\"},\"createAt\":\"1700000000000\"}";
    }
}
