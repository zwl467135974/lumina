package io.lumina.agent.service.support;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Pattern;

/**
 * Webhook 入站签名：HMAC-SHA256 over {@code timestamp.nonce.原始报文}
 *
 * <p>三个头缺一不可：
 * <ul>
 *   <li>{@code X-Lumina-Timestamp}：Unix 秒，与服务端时间相差不得超过 5 分钟（限定签名有效期）</li>
 *   <li>{@code X-Lumina-Nonce}：每次请求唯一的随机串（配合时间窗在 Redis 里防重放）</li>
 *   <li>{@code X-Lumina-Signature}：{@code sha256=<hex>}，hex 为 HMAC-SHA256(secret, "{timestamp}.{nonce}.{body}")</li>
 * </ul>
 * 与出站 {@code WebhookSender} 的 {@code X-Lumina-Signature: sha256=<hex>} 格式保持一致，区别是入站把时间戳与
 * nonce 纳入签名内容——出站签名没有这两项，无法防重放。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class WebhookSignatureVerifier {

    public static final String HEADER_TIMESTAMP = "X-Lumina-Timestamp";

    public static final String HEADER_NONCE = "X-Lumina-Nonce";

    public static final String HEADER_SIGNATURE = "X-Lumina-Signature";

    /** 允许的时钟偏差：签名有效期窗口 */
    public static final Duration MAX_CLOCK_SKEW = Duration.ofMinutes(5);

    private static final String SIGNATURE_PREFIX = "sha256=";

    private static final Pattern TIMESTAMP = Pattern.compile("-?\\d{1,15}");

    private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9._:\\-]{8,128}");

    private static final Pattern SIGNATURE = Pattern.compile("sha256=[0-9a-fA-F]{64}");

    private WebhookSignatureVerifier() {
    }

    /** 签名内容：timestamp + "." + nonce + "." + 报文原始字节 */
    public static byte[] signingInput(String timestamp, String nonce, byte[] body) {
        byte[] prefix = (timestamp + "." + nonce + ".").getBytes(StandardCharsets.UTF_8);
        byte[] input = new byte[prefix.length + body.length];
        System.arraycopy(prefix, 0, input, 0, prefix.length);
        System.arraycopy(body, 0, input, prefix.length, body.length);
        return input;
    }

    /** 计算 {@code sha256=<hex>} 签名（给客户端示例 / 冒烟脚本与测试使用） */
    public static String sign(String secret, String timestamp, String nonce, byte[] body) {
        return SIGNATURE_PREFIX + hex(hmac(secret, signingInput(timestamp, nonce, body)));
    }

    /**
     * 校验签名
     *
     * @param now 服务端当前时间（便于测试）
     * @return 校验结果；只有 {@link Result#OK} 可以放行
     */
    public static Result verify(String secret, String timestamp, String nonce, String signature, byte[] body,
                                Instant now) {
        if (secret == null || secret.isEmpty()) {
            return Result.NO_SECRET;
        }
        if (timestamp == null || !TIMESTAMP.matcher(timestamp).matches()) {
            return Result.MISSING_HEADERS;
        }
        if (nonce == null || !NONCE.matcher(nonce).matches()) {
            return Result.MISSING_HEADERS;
        }
        if (signature == null || !SIGNATURE.matcher(signature).matches()) {
            return Result.MISSING_HEADERS;
        }
        long sentAt;
        try {
            sentAt = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            return Result.TIMESTAMP_INVALID;
        }
        long skew = Math.abs(now.getEpochSecond() - sentAt);
        if (skew > MAX_CLOCK_SKEW.getSeconds()) {
            return Result.TIMESTAMP_INVALID;
        }
        String expected = sign(secret, timestamp, nonce, body);
        // 十六进制不分大小写（有的客户端输出大写）；前缀 sha256= 已按小写校验过
        String presented = SIGNATURE_PREFIX + signature.substring(SIGNATURE_PREFIX.length())
                .toLowerCase(java.util.Locale.ROOT);
        // 常数时间比较：不因前缀相同而提前返回
        boolean matches = MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
        return matches ? Result.OK : Result.SIGNATURE_MISMATCH;
    }

    private static byte[] hmac(String secret, byte[] input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(input);
        } catch (Exception e) {
            throw new IllegalStateException("Webhook 签名计算失败", e);
        }
    }

    private static String hex(byte[] digest) {
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    /** 校验结果 */
    public enum Result {
        OK,
        NO_SECRET,
        MISSING_HEADERS,
        TIMESTAMP_INVALID,
        SIGNATURE_MISMATCH
    }
}
