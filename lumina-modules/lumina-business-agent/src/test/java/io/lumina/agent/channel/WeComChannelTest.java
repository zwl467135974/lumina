package io.lumina.agent.channel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.common.core.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * WeComChannel 单元测试
 *
 * <p>地址验证与消息解密都用企业微信官方文档的已知答案（见 {@link ChannelCryptoTest}）：
 * 签名、密文、corpId 全部来自文档示例，解出来的消息字段必须与文档明文一致。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WeComChannelTest {

    @Mock
    private ChannelHttp http;

    @Mock
    private ChannelTokenStore tokenStore;

    private final ObjectMapper mapper = new ObjectMapper();

    private WeComChannel channel;

    private JsonNode secrets;

    @BeforeEach
    void setUp() throws Exception {
        channel = new WeComChannel(http, mapper, tokenStore);
        secrets = mapper.readTree("{\"corpId\":\"" + ChannelCryptoTest.CORP_ID + "\",\"token\":\"" + ChannelCryptoTest.TOKEN
                + "\",\"aesKey\":\"" + ChannelCryptoTest.AES_KEY + "\",\"secret\":\"corp-secret-0123456789\",\"agentId\":\"1000002\"}");
        when(http.postJson(anyString(), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"errcode\":0,\"errmsg\":\"ok\"}"));
    }

    @Test
    void typeAndKeysMatchTheSpiContract() {
        assertThat(channel.type()).isEqualTo("WECOM");
        assertThat(channel.requiredSecretKeys()).containsExactlyInAnyOrder("corpId", "token", "aesKey", "secret", "agentId");
        assertThat(channel.ack().body()).isEqualTo("success");
        assertThat(channel.ack().status()).isEqualTo(200);
        assertThat(channel.maxMessageChars()).isEqualTo(1200);
    }

    @Test
    void urlVerificationReturnsTheDecryptedEchostr() {
        ChannelCallbackResult result = channel.parse(get(Map.of(
                "msg_signature", ChannelCryptoTest.SIGNATURE,
                "timestamp", ChannelCryptoTest.TIMESTAMP,
                "nonce", ChannelCryptoTest.NONCE,
                "echostr", ChannelCryptoTest.ENCRYPT)), secrets);

        assertThat(result).isInstanceOf(ChannelCallbackResult.Challenge.class);
        ChannelResponse response = ((ChannelCallbackResult.Challenge) result).response();
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.contentType()).isEqualTo(ChannelResponse.TEXT);
        // 官方示例：echostr 解密后的明文就是应答内容
        assertThat(response.body()).isEqualTo(ChannelCryptoTest.PLAIN_XML);
    }

    @Test
    void urlVerificationWithBadSignatureIsRejectedWithoutDecrypting() {
        Map<String, String> query = new HashMap<>();
        query.put("msg_signature", "0".repeat(40));
        query.put("timestamp", ChannelCryptoTest.TIMESTAMP);
        query.put("nonce", ChannelCryptoTest.NONCE);
        query.put("echostr", ChannelCryptoTest.ENCRYPT);
        assertRejected(channel.parse(get(query), secrets));

        assertRejected(channel.parse(get(Map.of("timestamp", "1", "nonce", "2", "echostr", "x")), secrets));
    }

    @Test
    void xmlMessageIsDecryptedAndMapped() {
        // 官方示例：密文、签名、corpId 全部取自企业微信文档，解出来的消息字段必须与文档明文一致
        String body = "<xml><ToUserName><![CDATA[" + ChannelCryptoTest.CORP_ID + "]]></ToUserName>"
                + "<Encrypt><![CDATA[" + ChannelCryptoTest.ENCRYPT + "]]></Encrypt></xml>";
        ChannelCallbackResult result = channel.parse(post(officialQuery(), body), secrets);

        assertThat(result).isInstanceOf(ChannelCallbackResult.Messages.class);
        InboundMessage message = ((ChannelCallbackResult.Messages) result).messages().get(0);
        assertThat(message.messageId()).isEqualTo("4561255354251345929");
        assertThat(message.platformUserId()).isEqualTo("mycreate");
        assertThat(message.text()).isEqualTo("hello");
        assertThat(message.groupChat()).isFalse();
        assertThat(message.chatId()).isEmpty();
        assertThat(message.replyAddress()).isEqualTo("mycreate");
        assertThat(message.receivedAt().getEpochSecond()).isEqualTo(1409659813L);
    }

    @Test
    void jsonMessageBodyIsSupported() {
        String body = mapper.createObjectNode()
                .put("tousername", ChannelCryptoTest.CORP_ID)
                .put("encrypt", ChannelCryptoTest.ENCRYPT)
                .put("agentid", "218").toString();
        ChannelCallbackResult result = channel.parse(post(officialQuery(), body), secrets);

        assertThat(result).isInstanceOf(ChannelCallbackResult.Messages.class);
    }

    @Test
    void signatureIsBoundToTheCiphertext() throws Exception {
        // 换一段密文但沿用原签名：签名必须失败（签名覆盖的是 encrypt 本身）
        String other = ChannelCryptoTest.weComEncrypt(ChannelCrypto.weComAesKey(ChannelCryptoTest.AES_KEY),
                "0123456789abcdef".getBytes(StandardCharsets.UTF_8),
                ChannelCryptoTest.PLAIN_XML.getBytes(StandardCharsets.UTF_8),
                ChannelCryptoTest.CORP_ID.getBytes(StandardCharsets.UTF_8));
        String body = "<xml><Encrypt><![CDATA[" + other + "]]></Encrypt></xml>";
        assertRejected(channel.parse(post(Map.of(
                "msg_signature", ChannelCryptoTest.SIGNATURE,
                "timestamp", ChannelCryptoTest.TIMESTAMP,
                "nonce", ChannelCryptoTest.NONCE), body), secrets));
    }

    @Test
    void ciphertextForAnotherCorpIsRejected() throws Exception {
        String other = ChannelCryptoTest.weComEncrypt(ChannelCrypto.weComAesKey(ChannelCryptoTest.AES_KEY),
                "0123456789abcdef".getBytes(StandardCharsets.UTF_8),
                ChannelCryptoTest.PLAIN_XML.getBytes(StandardCharsets.UTF_8),
                "someone-else".getBytes(StandardCharsets.UTF_8));
        String body = "<xml><Encrypt><![CDATA[" + other + "]]></Encrypt></xml>";
        Map<String, String> query = Map.of("msg_signature", ChannelCrypto.sha1HexSorted(ChannelCryptoTest.TOKEN, "1", "2", other),
                "timestamp", "1", "nonce", "2");
        assertRejected(channel.parse(post(query, body), secrets));
    }

    @Test
    void nonTextMessagesAreIgnored() throws Exception {
        String image = ChannelCryptoTest.PLAIN_XML.replace("<MsgType><![CDATA[text]]></MsgType>", "<MsgType><![CDATA[image]]></MsgType>")
                .replace("<Content><![CDATA[hello]]></Content>", "<PicUrl><![CDATA[http://x/y.png]]></PicUrl>");
        assertIgnored(channel.parse(encryptedCallback(image), secrets));

        String event = ChannelCryptoTest.PLAIN_XML.replace("<MsgType><![CDATA[text]]></MsgType>", "<MsgType><![CDATA[event]]></MsgType>")
                .replace("<Content><![CDATA[hello]]></Content>", "<Event><![CDATA[subscribe]]></Event>");
        assertIgnored(channel.parse(encryptedCallback(event), secrets));
    }

    @Test
    void groupMessageRepliesToTheChat() throws Exception {
        String group = ChannelCryptoTest.PLAIN_XML.replace("</xml>",
                "<ChatId><![CDATA[wrOgQhDgAAMYQiS5ol9G7gK9JVAAAA]]></ChatId><ChatType><![CDATA[group]]></ChatType></xml>");
        ChannelCallbackResult result = channel.parse(encryptedCallback(group), secrets);

        InboundMessage message = ((ChannelCallbackResult.Messages) result).messages().get(0);
        assertThat(message.groupChat()).isTrue();
        assertThat(message.chatId()).isEqualTo("wrOgQhDgAAMYQiS5ol9G7gK9JVAAAA");
        assertThat(message.replyAddress()).isEqualTo("wrOgQhDgAAMYQiS5ol9G7gK9JVAAAA");
    }

    @Test
    void doctypeInsideTheDecryptedXmlIsRejected() throws Exception {
        String evil = "<?xml version=\"1.0\"?><!DOCTYPE xml [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>"
                + "<xml><MsgType><![CDATA[text]]></MsgType><Content>&xxe;</Content>"
                + "<FromUserName><![CDATA[u1]]></FromUserName><MsgId>1</MsgId></xml>";
        assertRejected(channel.parse(encryptedCallback(evil), secrets));
    }

    @Test
    void bodyWithoutEncryptOrBadSecretsIsRejected() throws Exception {
        assertRejected(channel.parse(post(Map.of("msg_signature", "a", "timestamp", "1", "nonce", "2"),
                "<xml><ToUserName><![CDATA[x]]></ToUserName></xml>"), secrets));
        assertRejected(channel.parse(post(Map.of("msg_signature", "a", "timestamp", "1", "nonce", "2"), "garbage"), secrets));
        assertRejected(channel.parse(new ChannelCallback("PUT", Map.of(), Map.of(), new byte[0]), secrets));
        assertRejected(channel.parse(encryptedCallback(ChannelCryptoTest.PLAIN_XML), mapper.createObjectNode()));
    }

    @Test
    void extractEncryptReadsBothEncodings() {
        assertThat(channel.extractEncrypt("  <xml><Encrypt><![CDATA[abc]]></Encrypt></xml>")).isEqualTo("abc");
        assertThat(channel.extractEncrypt("{\"encrypt\":\"abc\",\"agentid\":1}")).isEqualTo("abc");
        assertThat(channel.extractEncrypt("{\"encrypt\":\"\"}")).isNull();
        assertThat(channel.extractEncrypt("<xml></xml>")).isNull();
        assertThat(channel.extractEncrypt("")).isNull();
        assertThat(channel.extractEncrypt("plain")).isNull();
    }

    @Test
    void sendUsesTheCachedTokenAndTargetsTheSender() throws Exception {
        when(tokenStore.get(anyString())).thenReturn("cached-token");

        channel.send(secrets, message(false), "**回答**");

        ArgumentCaptor<String> url = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).postJson(url.capture(), anyMap(), body.capture());
        assertThat(url.getValue()).isEqualTo(WeComChannel.API_BASE + "message/send?access_token=cached-token");
        JsonNode json = mapper.readTree(body.getValue());
        assertThat(json.path("touser").asText()).isEqualTo("mycreate");
        assertThat(json.path("msgtype").asText()).isEqualTo("markdown");
        assertThat(json.path("agentid").asLong()).isEqualTo(1000002L);
        assertThat(json.path("markdown").path("content").asText()).isEqualTo("**回答**");
        verify(http, never()).get(anyString());
    }

    @Test
    void groupReplyUsesChatIdInsteadOfTouser() throws Exception {
        when(tokenStore.get(anyString())).thenReturn("cached-token");

        channel.send(secrets, message(true), "回答");

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(http).postJson(anyString(), anyMap(), body.capture());
        JsonNode json = mapper.readTree(body.getValue());
        assertThat(json.path("chatid").asText()).isEqualTo("chat-1");
        assertThat(json.has("touser")).isFalse();
    }

    @Test
    void sendFetchesAndCachesTheTokenWhenMissing() throws Exception {
        when(tokenStore.get(anyString())).thenReturn(null);
        when(http.get(startsWith(WeComChannel.API_BASE + "gettoken?corpid=")))
                .thenReturn(new ChannelHttp.HttpResult(200,
                        "{\"errcode\":0,\"errmsg\":\"ok\",\"access_token\":\"fresh-token\",\"expires_in\":7200}"));
        when(http.postJson(anyString(), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"errcode\":0,\"errmsg\":\"ok\"}"));

        channel.send(secrets, message(false), "回答");

        ArgumentCaptor<String> cached = ArgumentCaptor.forClass(String.class);
        verify(tokenStore).put(cached.capture(), eq("fresh-token"), any());
        assertThat(cached.getValue()).startsWith(WeComChannel.TOKEN_KEY_PREFIX)
                .doesNotContain("corp-secret").doesNotContain(ChannelCryptoTest.CORP_ID);
    }

    @Test
    void sendRetriesOnceWhenThePlatformInvalidatesTheToken() throws Exception {
        when(tokenStore.get(anyString())).thenReturn("stale-token");
        when(http.postJson(anyString(), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"errcode\":42001,\"errmsg\":\"access_token expired\"}"))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"errcode\":0,\"errmsg\":\"ok\"}"));

        channel.send(secrets, message(false), "回答");

        verify(tokenStore).evict(anyString());
        verify(http, times(2)).postJson(anyString(), anyMap(), anyString());
    }

    @Test
    void sendSurfacesPlatformErrorsWithoutLeakingTheToken() {
        when(tokenStore.get(anyString())).thenReturn("cached-token");
        when(http.postJson(anyString(), anyMap(), anyString()))
                .thenReturn(new ChannelHttp.HttpResult(200, "{\"errcode\":60020,\"errmsg\":\"not allow to send\"}"));
        assertThatThrownBy(() -> channel.send(secrets, message(false), "回答"))
                .isInstanceOf(ChannelSendException.class).hasMessageContaining("60020");

        when(http.get(anyString())).thenReturn(new ChannelHttp.HttpResult(200, "{\"errcode\":40013,\"errmsg\":\"invalid corpid\"}"));
        when(tokenStore.get(anyString())).thenReturn(null);
        assertThatThrownBy(() -> channel.send(secrets, message(false), "回答"))
                .isInstanceOf(ChannelSendException.class).hasMessageContaining("40013");
        verify(http, times(1)).postJson(anyString(), anyMap(), anyString());
    }

    @Test
    void verifyReportsThePlatformOutcome() {
        when(http.get(anyString())).thenReturn(
                new ChannelHttp.HttpResult(200, "{\"errcode\":0,\"access_token\":\"t\",\"expires_in\":7200}"));
        ChannelVerifyResult ok = channel.verify(secrets);
        assertThat(ok.verified()).isTrue();
        assertThat(ok.detail()).contains("7200").doesNotContain("corp-secret");

        when(http.get(anyString())).thenReturn(new ChannelHttp.HttpResult(200, "{\"errcode\":40001,\"errmsg\":\"secret错误\"}"));
        assertThat(channel.verify(secrets).verified()).isFalse();

        when(http.get(anyString())).thenReturn(new ChannelHttp.HttpResult(0, ""));
        assertThat(channel.verify(secrets).detail()).contains("无法连接");
    }

    @Test
    void validateSecretsFlagsFormatProblems() throws Exception {
        assertThat(channel.validateSecrets(secrets)).isEmpty();
        assertThat(channel.validateSecrets(mapper.createObjectNode())).hasSize(5);
        assertThat(channel.validateSecrets(mapper.readTree("{\"corpId\":\"c\",\"token\":\"t\",\"aesKey\":\"too-short\","
                + "\"secret\":\"s\",\"agentId\":\"abc\"}")))
                .anyMatch(problem -> problem.contains("EncodingAESKey"))
                .anyMatch(problem -> problem.contains("agentId"));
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

    private static ChannelCallback get(Map<String, String> query) {
        return new ChannelCallback("GET", query, Map.of(), new byte[0]);
    }

    private static ChannelCallback post(Map<String, String> query, String body) {
        return new ChannelCallback("POST", query, Map.of(), body.getBytes(StandardCharsets.UTF_8));
    }

    /** 用通道自己的密钥加密一段消息 XML，并按平台规则算好签名 */
    private static ChannelCallback encryptedCallback(String plainXml) throws Exception {
        String cipher = encrypted(plainXml);
        return post(signedQuery(cipher), "<xml><Encrypt><![CDATA[" + cipher + "]]></Encrypt></xml>");
    }

    private static String encrypted(String plainXml) throws Exception {
        return ChannelCryptoTest.weComEncrypt(ChannelCrypto.weComAesKey(ChannelCryptoTest.AES_KEY),
                "0123456789abcdef".getBytes(StandardCharsets.UTF_8),
                plainXml.getBytes(StandardCharsets.UTF_8),
                ChannelCryptoTest.CORP_ID.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, String> signedQuery(String cipher) {
        return Map.of("msg_signature", ChannelCrypto.sha1HexSorted(ChannelCryptoTest.TOKEN, "1409659813", "1372623149", cipher),
                "timestamp", "1409659813", "nonce", "1372623149");
    }

    /** 官方示例的查询串：msg_signature / timestamp / nonce */
    private static Map<String, String> officialQuery() {
        return Map.of("msg_signature", ChannelCryptoTest.SIGNATURE,
                "timestamp", ChannelCryptoTest.TIMESTAMP, "nonce", ChannelCryptoTest.NONCE);
    }

    private static InboundMessage message(boolean group) {
        return new InboundMessage("m1", "mycreate", "mycreate", group ? "chat-1" : "", group, "问题",
                java.time.Instant.now(), group ? "chat-1" : "mycreate");
    }
}
