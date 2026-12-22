package io.lumina.agent.service.support;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * WebhookSignatureVerifier 单元测试
 *
 * <p>固定住签名内容（timestamp.nonce.报文）与放行条件：三个头齐全、时间在 5 分钟窗口内、HMAC 一致。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class WebhookSignatureVerifierTest {

    private static final String SECRET = "s3cr3t-0123456789-abcdefghijklmnopqrstuvwxyz";

    private static final byte[] BODY = "{\"event\":\"deploy\",\"ok\":true}".getBytes(StandardCharsets.UTF_8);

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    private static final String TIMESTAMP = String.valueOf(NOW.getEpochSecond());

    private static final String NONCE = "0123456789abcdef";

    @Test
    void aCorrectlySignedRequestPasses() {
        String signature = WebhookSignatureVerifier.sign(SECRET, TIMESTAMP, NONCE, BODY);

        assertThat(signature).startsWith("sha256=").hasSize("sha256=".length() + 64);
        assertThat(verify(signature, NOW)).isEqualTo(WebhookSignatureVerifier.Result.OK);
    }

    @Test
    void theSignatureIsDeterministicAndDependsOnEverySignedPart() {
        String signature = WebhookSignatureVerifier.sign(SECRET, TIMESTAMP, NONCE, BODY);

        assertThat(WebhookSignatureVerifier.sign(SECRET, TIMESTAMP, NONCE, BODY)).isEqualTo(signature);
        assertThat(WebhookSignatureVerifier.sign(SECRET, TIMESTAMP + "1", NONCE, BODY)).isNotEqualTo(signature);
        assertThat(WebhookSignatureVerifier.sign(SECRET, TIMESTAMP, NONCE + "x", BODY)).isNotEqualTo(signature);
        assertThat(WebhookSignatureVerifier.sign(SECRET, TIMESTAMP, NONCE, "{\"event\":\"deploy\",\"ok\":false}"
                .getBytes(StandardCharsets.UTF_8))).isNotEqualTo(signature);
        assertThat(WebhookSignatureVerifier.sign("other-secret-0123456789-abcdefghijklmnop", TIMESTAMP, NONCE, BODY))
                .isNotEqualTo(signature);
    }

    @Test
    void signatureIsComputedOverTheRawBytesNotADecodedString() {
        // 中文报文：按 UTF-8 字节签名，解码再编码可能得到不同的字节
        byte[] body = "事件=部署".getBytes(StandardCharsets.UTF_8);
        String signature = WebhookSignatureVerifier.sign(SECRET, TIMESTAMP, NONCE, body);

        assertThat(WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, NONCE, signature, body, NOW))
                .isEqualTo(WebhookSignatureVerifier.Result.OK);
        byte[] latin1 = "事件=部署".getBytes(StandardCharsets.ISO_8859_1);
        assertThat(WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, NONCE, signature, latin1, NOW))
                .isEqualTo(WebhookSignatureVerifier.Result.SIGNATURE_MISMATCH);
    }

    @Test
    void missingOrMalformedHeadersAreRejectedBeforeAnyCrypto() {
        String signature = WebhookSignatureVerifier.sign(SECRET, TIMESTAMP, NONCE, BODY);

        assertThat(WebhookSignatureVerifier.verify(SECRET, null, NONCE, signature, BODY, NOW))
                .isEqualTo(WebhookSignatureVerifier.Result.MISSING_HEADERS);
        assertThat(WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, NONCE, null, BODY, NOW))
                .isEqualTo(WebhookSignatureVerifier.Result.MISSING_HEADERS);
        assertThat(WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, null, signature, BODY, NOW))
                .isEqualTo(WebhookSignatureVerifier.Result.MISSING_HEADERS);
        // nonce 太短（可被穷举）、签名格式不对
        assertThat(WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, "short", signature, BODY, NOW))
                .isEqualTo(WebhookSignatureVerifier.Result.MISSING_HEADERS);
        assertThat(WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, NONCE, "sha256=zz", BODY, NOW))
                .isEqualTo(WebhookSignatureVerifier.Result.MISSING_HEADERS);
        assertThat(WebhookSignatureVerifier.verify(SECRET, "not-a-number", NONCE, signature, BODY, NOW))
                .isEqualTo(WebhookSignatureVerifier.Result.MISSING_HEADERS);
    }

    @Test
    void requestsOutsideTheClockWindowAreRejected() {
        String signature = WebhookSignatureVerifier.sign(SECRET, TIMESTAMP, NONCE, BODY);
        long window = WebhookSignatureVerifier.MAX_CLOCK_SKEW.getSeconds();

        assertThat(WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, NONCE, signature, BODY,
                NOW.plusSeconds(window))).isEqualTo(WebhookSignatureVerifier.Result.OK);
        assertThat(WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, NONCE, signature, BODY,
                NOW.minusSeconds(window))).isEqualTo(WebhookSignatureVerifier.Result.OK);
        assertThat(WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, NONCE, signature, BODY,
                NOW.plusSeconds(window + 1))).isEqualTo(WebhookSignatureVerifier.Result.TIMESTAMP_INVALID);
        assertThat(WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, NONCE, signature, BODY,
                NOW.minusSeconds(window + 1))).isEqualTo(WebhookSignatureVerifier.Result.TIMESTAMP_INVALID);
        // 时间戳头被改动但签名没变：时间窗内也会因为签名内容不一致而被拒
        assertThat(WebhookSignatureVerifier.verify(SECRET, String.valueOf(NOW.getEpochSecond() + 30), NONCE,
                signature, BODY, NOW)).isEqualTo(WebhookSignatureVerifier.Result.SIGNATURE_MISMATCH);
    }

    @Test
    void aTamperedSignatureOrMissingSecretNeverPasses() {
        String signature = WebhookSignatureVerifier.sign(SECRET, TIMESTAMP, NONCE, BODY);
        char replacement = signature.charAt(signature.length() - 1) == '0' ? '1' : '0';
        String tampered = signature.substring(0, signature.length() - 1) + replacement;

        assertThat(verify(tampered, NOW)).isEqualTo(WebhookSignatureVerifier.Result.SIGNATURE_MISMATCH);
        assertThat(WebhookSignatureVerifier.verify(null, TIMESTAMP, NONCE, signature, BODY, NOW))
                .isEqualTo(WebhookSignatureVerifier.Result.NO_SECRET);
        assertThat(WebhookSignatureVerifier.verify("", TIMESTAMP, NONCE, signature, BODY, NOW))
                .isEqualTo(WebhookSignatureVerifier.Result.NO_SECRET);
    }

    @Test
    void uppercaseHexSignaturesAreAcceptedButThePrefixIsCaseSensitive() {
        String signature = WebhookSignatureVerifier.sign(SECRET, TIMESTAMP, NONCE, BODY);
        String tail = signature.substring("sha256=".length());

        assertThat(WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, NONCE, "sha256=" + tail.toUpperCase(Locale.ROOT), BODY, NOW))
                .isEqualTo(WebhookSignatureVerifier.Result.OK);
        assertThat(WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, NONCE, "SHA256=" + tail, BODY, NOW))
                .isEqualTo(WebhookSignatureVerifier.Result.MISSING_HEADERS);
    }

    @Test
    void theSigningInputIsTheConcatenationUsedByClients() {
        byte[] input = WebhookSignatureVerifier.signingInput(TIMESTAMP, NONCE, BODY);

        assertThat(new String(input, StandardCharsets.UTF_8))
                .isEqualTo(TIMESTAMP + "." + NONCE + "." + new String(BODY, StandardCharsets.UTF_8));
    }

    private WebhookSignatureVerifier.Result verify(String signature, Instant now) {
        return WebhookSignatureVerifier.verify(SECRET, TIMESTAMP, NONCE, signature, BODY, now);
    }
}
