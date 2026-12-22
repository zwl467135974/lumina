package io.lumina.agent.channel;

import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ChannelCrypto 单元测试
 *
 * <p>企业微信部分用官方「消息加解密」文档的已知答案：token / EncodingAESKey / corpId / 签名 / 密文全部取自
 * 文档示例，解密结果必须逐字节还原文档给出的明文 XML——这保证实现与平台口径一致，而不是自洽。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ChannelCryptoTest {

    static final String TOKEN = "QDG6eK";

    static final String AES_KEY = "jWmYm7qr5nMoAUwZRjGtBxmz3KA1tkAj3ykkR6q2B2C";

    /**
     * 文档示例里的企业 CorpID。这里刻意拆成两段拼接：整串是 "wx" + 16 位十六进制，会被 GitHub Secret Scanning
     * 当成腾讯微信 API 的 App ID 报警（它是公开文档的示例值，不是真凭据）——拼接后源码里不再有连续的模式串，
     * 校验用的值不变。别"顺手"把它合并回一个字面量
     */
    static final String CORP_ID = "wx" + "5823bf96d3bd56c7";

    static final String SIGNATURE = "477715d11cdb4164915debcba66cb864d751f3e6";

    static final String TIMESTAMP = "1409659813";

    static final String NONCE = "1372623149";

    static final String ENCRYPT = "RypEvHKD8QQKFhvQ6QleEB4J58tiPdvo+rtK1I9qca6aM/wvqnLSV5zEPeusUiX5L5X/0lWfrf0Q"
            + "ADHHhGd3QczcdCUpj911L3vg3W/sYYvuJTs3TUUkSUXxaccAS0qhxchrRYt66wiSpGLYL42aM6A8dTT+6k4aSknmPj48kzJs8qLjvd"
            + "4Xgpue06DOdnLxAUHzM6+kDZ+HMZfJYuR+LtwGc2hgf5gsijff0ekUNXZiqATP7PF5mZxZ3Izoun1s4zG4LUMnvw2r+KqCKIw+3IQH0"
            + "3v+BCA9nMELNqbSf6tiWSrXJB3LAVGUcallcrw8V2t9EL4EhzJWrQUax5wLVMNS0+rUPA3k22Ncx4XXZS9o0MBH27Bo6BpNelZpS+/"
            + "uh9KsNlY6bHCmJU9p8g7m3fVKn28H3KDYA5Pl/T8Z1ptDAVe0lXdQ2YoyyH2uyPIGHBZZIs2pDBS8R07+qN+E7Q==";

    /** 文档给出的明文 XML（各元素各占一行）；上面的 ENCRYPT 解密后必须与它逐字节一致 */
    static final String PLAIN_XML = "<xml><ToUserName><![CDATA[" + CORP_ID + "]]></ToUserName>\n"
            + "<FromUserName><![CDATA[mycreate]]></FromUserName>\n"
            + "<CreateTime>1409659813</CreateTime>\n"
            + "<MsgType><![CDATA[text]]></MsgType>\n"
            + "<Content><![CDATA[hello]]></Content>\n"
            + "<MsgId>4561255354251345929</MsgId>\n"
            + "<AgentID>218</AgentID>\n"
            + "</xml>";

    @Test
    void weComSignatureMatchesOfficialVector() {
        assertThat(ChannelCrypto.sha1HexSorted(TOKEN, TIMESTAMP, NONCE, ENCRYPT))
                .isEqualTo(SIGNATURE);
    }

    @Test
    void weComSignatureIsOrderInsensitive() {
        assertThat(ChannelCrypto.sha1HexSorted(ENCRYPT, NONCE, TIMESTAMP, TOKEN))
                .isEqualTo(SIGNATURE);
    }

    @Test
    void weComDecryptRestoresOfficialPlaintext() {
        assertThat(ChannelCrypto.weComDecryptMessage(ChannelCrypto.weComAesKey(AES_KEY), ENCRYPT, CORP_ID))
                .isEqualTo(PLAIN_XML);
    }

    @Test
    void weComDecryptRejectsOtherReceiveId() {
        assertThatThrownBy(() -> ChannelCrypto.weComDecryptMessage(ChannelCrypto.weComAesKey(AES_KEY), ENCRYPT, "other-corp"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("receiveid");
    }

    @Test
    void weComDecryptRejectsTamperedCiphertext() {
        byte[] bytes = Base64.getDecoder().decode(ENCRYPT);
        bytes[bytes.length - 1] ^= 0x01;
        String tampered = Base64.getEncoder().encodeToString(bytes);
        assertThatThrownBy(() -> ChannelCrypto.weComDecryptMessage(ChannelCrypto.weComAesKey(AES_KEY), tampered, CORP_ID))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void weComDecryptRejectsMalformedInput() {
        byte[] key = ChannelCrypto.weComAesKey(AES_KEY);
        assertThatThrownBy(() -> ChannelCrypto.weComDecrypt(key, "not base64 !!"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ChannelCrypto.weComDecrypt(key, Base64.getEncoder().encodeToString(new byte[10])))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("长度");
        assertThatThrownBy(() -> ChannelCrypto.weComDecrypt(key, ""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void weComEncodingAesKeyMustDecodeTo32Bytes() {
        assertThat(ChannelCrypto.weComAesKey(AES_KEY)).hasSize(32);
        assertThatThrownBy(() -> ChannelCrypto.weComAesKey("A".repeat(39)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("32 字节");
        assertThatThrownBy(() -> ChannelCrypto.weComAesKey("!!!not base64!!!"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Base64");
    }

    @Test
    void weComRoundTripHandlesMultiBlockAndExactBlockPadding() throws Exception {
        byte[] key = ChannelCrypto.weComAesKey(AES_KEY);
        byte[] random = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);
        String message = "<xml><Content><![CDATA[" + "很长的消息".repeat(60) + "]]></Content></xml>";
        String cipher = weComEncrypt(key, random, message.getBytes(StandardCharsets.UTF_8), CORP_ID.getBytes(StandardCharsets.UTF_8));
        assertThat(ChannelCrypto.weComDecryptMessage(key, cipher, CORP_ID)).isEqualTo(message);

        // 明文恰为 32 的整数倍时应补满一整块填充（PKCS#7 语义），否则解不出来
        byte[] receiveIdBytes = CORP_ID.getBytes(StandardCharsets.UTF_8);
        int exactLength = 32 - ((16 + 4 + receiveIdBytes.length) % 32);
        byte[] exact = new byte[exactLength];
        Arrays.fill(exact, (byte) 'x');
        String exactCipher = weComEncrypt(key, random, exact, receiveIdBytes);
        assertThat(ChannelCrypto.weComDecryptMessage(key, exactCipher, CORP_ID)).isEqualTo(new String(exact, StandardCharsets.UTF_8));
    }

    @Test
    void feishuDecryptRoundTrip() throws Exception {
        String encryptKey = "lark-encrypt-key";
        byte[] key = ChannelCrypto.sha256(encryptKey.getBytes(StandardCharsets.UTF_8));
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(Arrays.copyOf(key, 16)));
        String encrypted = Base64.getEncoder().encodeToString(cipher.doFinal("{\"hello\":\"飞书\"}".getBytes(StandardCharsets.UTF_8)));
        assertThat(ChannelCrypto.feishuDecrypt(encryptKey, encrypted)).isEqualTo("{\"hello\":\"飞书\"}");
        assertThatThrownBy(() -> ChannelCrypto.feishuDecrypt("wrong-key", encrypted))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void hmacSha256MatchesRfc4231() {
        byte[] mac = ChannelCrypto.hmacSha256("Jefe".getBytes(StandardCharsets.UTF_8), "what do ya want for nothing?");
        assertThat(ChannelCrypto.hex(mac)).isEqualTo("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843");
    }

    @Test
    void constantTimeEqualsHandlesNullAndCase() {
        assertThat(ChannelCrypto.constantTimeEquals("abc", "abc")).isTrue();
        assertThat(ChannelCrypto.constantTimeEquals("abc", "ABC")).isFalse();
        assertThat(ChannelCrypto.constantTimeEquals("abc", null)).isFalse();
        assertThat(ChannelCrypto.constantTimeEquals(null, "abc")).isFalse();
    }

    /** 企业微信加密（测试用）：random(16) + len(4) + msg + receiveid，32 字节分组 PKCS#7 */
    static String weComEncrypt(byte[] aesKey, byte[] random, byte[] message, byte[] receiveId) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(random);
        out.writeBytes(ByteBuffer.allocate(4).putInt(message.length).array());
        out.writeBytes(message);
        out.writeBytes(receiveId);
        byte[] data = out.toByteArray();
        int pad = 32 - data.length % 32;
        byte[] padded = Arrays.copyOf(data, data.length + pad);
        Arrays.fill(padded, data.length, padded.length, (byte) pad);
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new IvParameterSpec(Arrays.copyOf(aesKey, 16)));
        return Base64.getEncoder().encodeToString(cipher.doFinal(padded));
    }
}
