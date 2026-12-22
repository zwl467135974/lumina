package io.lumina.agent.channel;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;

/**
 * 通道协议用到的密码学原语（只依赖 JDK）
 *
 * <ul>
 *   <li>钉钉机器人回调：{@code sign = Base64(HMAC-SHA256(appSecret, timestamp + "\n" + appSecret))}</li>
 *   <li>企业微信回调：签名 {@code sha1(sort(token, timestamp, nonce, encrypt))}；
 *       AES-256-CBC，密钥 = Base64Decode(EncodingAESKey + "=")，IV = 密钥前 16 字节，
 *       明文 = random(16) + msg_len(4, 网络序) + msg + receiveid，填充为 32 字节分组的 PKCS#7</li>
 *   <li>飞书事件订阅：AES-256-CBC，密钥 = SHA-256(encryptKey)，IV = 密钥前 16 字节，PKCS#7</li>
 * </ul>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class ChannelCrypto {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private ChannelCrypto() {
    }

    public static byte[] hmacSha256(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 计算失败", e);
        }
    }

    public static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 计算失败", e);
        }
    }

    public static String sha256Hex(String data) {
        return hex(sha256(data.getBytes(StandardCharsets.UTF_8)));
    }

    public static String hex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xFF;
            out[i * 2] = HEX[value >>> 4];
            out[i * 2 + 1] = HEX[value & 0x0F];
        }
        return new String(out);
    }

    /** 企业微信签名：各段字典序排序后拼接再做 SHA-1，小写十六进制 */
    public static String sha1HexSorted(String... parts) {
        String[] sorted = parts.clone();
        Arrays.sort(sorted);
        StringBuilder joined = new StringBuilder();
        for (String part : sorted) {
            joined.append(part);
        }
        try {
            return hex(MessageDigest.getInstance("SHA-1").digest(joined.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-1 计算失败", e);
        }
    }

    /** 常量时间比较（签名校验不能用 String.equals） */
    public static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }

    /** 企业微信 EncodingAESKey（43 位）补 "=" 后 Base64 解码，必须是 32 字节 */
    public static byte[] weComAesKey(String encodingAesKey) {
        byte[] key;
        try {
            key = Base64.getDecoder().decode(encodingAesKey + "=");
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("EncodingAESKey 不是合法的 Base64");
        }
        if (key.length != 32) {
            throw new IllegalArgumentException("EncodingAESKey 解码后不是 32 字节");
        }
        return key;
    }

    /**
     * 企业微信解密并取出消息体：校验 receiveid 必须等于本企业，防止拿别家企业的密文来撞库
     *
     * @param aesKey   32 字节 AESKey
     * @param cipher   密文（Base64）
     * @param receiveId 本企业 corpId
     * @return 明文消息（XML）
     * @throws IllegalArgumentException Base64 / 填充 / 长度 / receiveid 不合法
     */
    public static String weComDecryptMessage(byte[] aesKey, String cipher, String receiveId) {
        byte[] plain = weComDecrypt(aesKey, cipher);
        if (plain.length < 20) {
            throw new IllegalArgumentException("明文过短");
        }
        int length = ((plain[16] & 0xFF) << 24) | ((plain[17] & 0xFF) << 16) | ((plain[18] & 0xFF) << 8) | (plain[19] & 0xFF);
        if (length < 0 || 20 + length > plain.length) {
            throw new IllegalArgumentException("消息长度字段非法");
        }
        String message = new String(plain, 20, length, StandardCharsets.UTF_8);
        String actualReceiveId = new String(plain, 20 + length, plain.length - 20 - length, StandardCharsets.UTF_8);
        if (!receiveId.equals(actualReceiveId)) {
            throw new IllegalArgumentException("receiveid 不匹配");
        }
        return message;
    }

    /**
     * 企业微信 AES-256-CBC(NoPadding) 解密后去掉 32 字节分组的 PKCS#7 填充
     */
    static byte[] weComDecrypt(byte[] aesKey, String cipher) {
        byte[] cipherBytes;
        try {
            cipherBytes = Base64.getDecoder().decode(cipher);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("密文不是合法的 Base64");
        }
        if (cipherBytes.length == 0 || cipherBytes.length % 16 != 0) {
            throw new IllegalArgumentException("密文长度非法");
        }
        byte[] plain = decryptAes(aesKey, Arrays.copyOf(aesKey, 16), cipherBytes, "AES/CBC/NoPadding");
        int pad = plain[plain.length - 1] & 0xFF;
        if (pad < 1 || pad > 32 || pad > plain.length) {
            throw new IllegalArgumentException("填充非法");
        }
        for (int i = plain.length - pad; i < plain.length; i++) {
            if ((plain[i] & 0xFF) != pad) {
                throw new IllegalArgumentException("填充非法");
            }
        }
        return Arrays.copyOf(plain, plain.length - pad);
    }

    /**
     * 飞书事件体解密（配置了 Encrypt Key 时回调体为 {@code {"encrypt": "<base64>"}}）
     */
    public static String feishuDecrypt(String encryptKey, String cipher) {
        byte[] key = sha256(encryptKey.getBytes(StandardCharsets.UTF_8));
        byte[] cipherBytes;
        try {
            cipherBytes = Base64.getDecoder().decode(cipher);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("密文不是合法的 Base64");
        }
        if (cipherBytes.length == 0 || cipherBytes.length % 16 != 0) {
            throw new IllegalArgumentException("密文长度非法");
        }
        return new String(decryptAes(key, Arrays.copyOf(key, 16), cipherBytes, "AES/CBC/PKCS5Padding"),
                StandardCharsets.UTF_8);
    }

    private static byte[] decryptAes(byte[] key, byte[] iv, byte[] data, String transformation) {
        try {
            Cipher cipher = Cipher.getInstance(transformation);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return cipher.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("解密失败", e);
        }
    }
}
