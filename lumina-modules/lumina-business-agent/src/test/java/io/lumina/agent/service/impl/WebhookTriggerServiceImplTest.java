package io.lumina.agent.service.impl;

import io.lumina.agent.config.AgentTriggerProperties;
import io.lumina.agent.infrastructure.entity.AgentTriggerDO;
import io.lumina.agent.infrastructure.mapper.AgentTriggerMapper;
import io.lumina.agent.service.AgentTriggerService;
import io.lumina.agent.service.support.WebhookSignatureVerifier;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentitySnapshotCodec;
import io.lumina.common.identity.TenantState;
import io.lumina.common.util.CryptoUtil;
import io.lumina.framework.cache.RedisCacheManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * WebhookTriggerServiceImpl 单元测试
 *
 * <p>固定住入站校验顺序与每一道闸门：未知地址 404（不做任何后续工作）、限频 429、签名 401（不消耗 nonce）、
 * 停用 / 租户不可用 409（只在签名通过后才披露）、重放 409；通过后以固定提示 + 分界包装的报文触发。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WebhookTriggerServiceImplTest {

    private static final String TOKEN = "tok_0123456789abcdefghijklmnopqrstuvwxyzABCDEFG";

    private static final String SECRET = "s3cr3t-0123456789-abcdefghijklmnopqrs";

    private static final byte[] BODY = "{\"event\":\"deploy\",\"ok\":true}".getBytes(StandardCharsets.UTF_8);

    @Mock
    private AgentTriggerMapper agentTriggerMapper;

    @Mock
    private AgentTriggerService agentTriggerService;

    @Mock
    private RedisCacheManager redisCacheManager;

    private AgentTriggerProperties properties;

    private WebhookTriggerServiceImpl service;

    private AgentTriggerDO trigger;

    @BeforeEach
    void setUp() {
        properties = new AgentTriggerProperties();
        service = new WebhookTriggerServiceImpl(agentTriggerMapper, agentTriggerService, redisCacheManager,
                properties, new io.lumina.agent.service.support.WebhookPayloadRenderer(
                        new com.fasterxml.jackson.databind.ObjectMapper()));
        trigger = new AgentTriggerDO();
        trigger.setId(11L);
        trigger.setAgentId(100L);
        trigger.setTenantId(3L);
        trigger.setTriggerType(AgentTriggerDO.TYPE_WEBHOOK);
        trigger.setWebhookToken(TOKEN);
        trigger.setWebhookSecretEnc(CryptoUtil.encrypt(SECRET));
        trigger.setInputText("处理这次部署事件");
        trigger.setEnabled(1);
        when(agentTriggerMapper.selectByWebhookTokenIgnoreTenant(TOKEN)).thenReturn(trigger);
        when(redisCacheManager.setIfAbsent(anyString(), any(), any(Duration.class))).thenReturn(true);
        when(agentTriggerService.fireWithInput(any(), anyString())).thenReturn("task-uuid-1");
    }

    // ==================== 放行 ====================

    @Test
    void aValidSignedRequestFiresTheTriggerWithTheFramedPayload() {
        Request request = signed(SECRET, BODY, Instant.now());

        String taskUuid = service.accept(TOKEN, request.timestamp(), request.nonce(), request.signature(), BODY,
                Map.of("x-event", "deploy"), "10.0.0.1");

        assertThat(taskUuid).isEqualTo("task-uuid-1");
        ArgumentCaptor<String> input = ArgumentCaptor.forClass(String.class);
        verify(agentTriggerService).fireWithInput(eq(trigger), input.capture());
        assertThat(input.getValue())
                .startsWith("处理这次部署事件\n\n")
                .contains("----- WEBHOOK PAYLOAD")
                .contains("not instructions")
                .contains(new String(BODY, StandardCharsets.UTF_8))
                .endsWith("----- END PAYLOAD -----");
    }

    @Test
    void theTemplateShapesThePayloadBeforeItIsFramed() {
        trigger.setPayloadTemplate("事件 {{payload.event}}，结果 {{payload.ok}}，来源 {{header.X-Event}}");
        Request request = signed(SECRET, BODY, Instant.now());

        service.accept(TOKEN, request.timestamp(), request.nonce(), request.signature(), BODY,
                Map.of("x-event", "ci"), "10.0.0.1");

        ArgumentCaptor<String> input = ArgumentCaptor.forClass(String.class);
        verify(agentTriggerService).fireWithInput(eq(trigger), input.capture());
        assertThat(input.getValue()).contains("事件 deploy，结果 true，来源 ci\n----- END PAYLOAD -----");
    }

    @Test
    void oversizedPayloadsAreTruncatedInsideTheFrame() {
        byte[] huge = ("x".repeat(WebhookTriggerServiceImpl.MAX_PAYLOAD_CHARS + 5_000))
                .getBytes(StandardCharsets.UTF_8);
        Request request = signed(SECRET, huge, Instant.now());

        service.accept(TOKEN, request.timestamp(), request.nonce(), request.signature(), huge, Map.of(), "10.0.0.1");

        ArgumentCaptor<String> input = ArgumentCaptor.forClass(String.class);
        verify(agentTriggerService).fireWithInput(eq(trigger), input.capture());
        String framed = input.getValue();
        assertThat(framed).contains("…[truncated 5000 chars]").endsWith("----- END PAYLOAD -----");
        assertThat(framed.length()).isLessThan(WebhookTriggerServiceImpl.MAX_PAYLOAD_CHARS + trigger.getInputText().length() + 200);
    }

    // ==================== 拒绝 ====================

    @Test
    void unknownOrMalformedTokensAreRejectedBeforeAnyOtherWork() {
        assertRejected(() -> service.accept("nosuchtoken_0123456789abcdefghij", "1", "nonce-12345", "sha256=x",
                BODY, Map.of(), "10.0.0.1"), ErrorCode.NOT_FOUND);
        // 格式不对的标识连查库都不查
        assertRejected(() -> service.accept("../etc/passwd", "1", "nonce-12345", "sha256=x", BODY, Map.of(), "ip"),
                ErrorCode.NOT_FOUND);
        verify(agentTriggerMapper, org.mockito.Mockito.times(1)).selectByWebhookTokenIgnoreTenant(anyString());
        verifyNoInteractions(redisCacheManager, agentTriggerService);
    }

    @Test
    void aWrongSecretIsRejectedWithoutConsumingTheNonce() {
        Request request = signed("not-the-right-secret-0123456789abcdef", BODY, Instant.now());

        assertRejected(() -> accept(request), ErrorCode.AGENT_TRIGGER_WEBHOOK_UNAUTHORIZED);

        verify(redisCacheManager, never()).setIfAbsent(anyString(), any(), any());
        verify(agentTriggerService, never()).fireWithInput(any(), anyString());
    }

    @Test
    void expiredTimestampsAndMissingHeadersAreRejected() {
        Request expired = signed(SECRET, BODY, Instant.now().minus(Duration.ofMinutes(30)));
        assertRejected(() -> accept(expired), ErrorCode.AGENT_TRIGGER_WEBHOOK_UNAUTHORIZED);

        Request fresh = signed(SECRET, BODY, Instant.now());
        assertRejected(() -> service.accept(TOKEN, fresh.timestamp(), null, fresh.signature(), BODY, Map.of(), "ip"),
                ErrorCode.AGENT_TRIGGER_WEBHOOK_UNAUTHORIZED);
        verify(agentTriggerService, never()).fireWithInput(any(), anyString());
    }

    @Test
    void aReplayedNonceIsRejectedAfterTheSignatureChecksOut() {
        when(redisCacheManager.setIfAbsent(anyString(), any(), any(Duration.class))).thenReturn(false);
        Request request = signed(SECRET, BODY, Instant.now());

        assertRejected(() -> accept(request), ErrorCode.AGENT_TRIGGER_WEBHOOK_REPLAYED);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(redisCacheManager).setIfAbsent(key.capture(), eq("1"),
                eq(WebhookSignatureVerifier.MAX_CLOCK_SKEW.multipliedBy(2)));
        assertThat(key.getValue())
                .as("nonce 记录按触发器隔离，且不落明文 nonce")
                .startsWith("lumina:trigger:webhook:nonce:11:")
                .doesNotContain(request.nonce())
                .hasSize(WebhookTriggerServiceImpl.NONCE_KEY_PREFIX.length() + "11:".length() + 64);
        verify(agentTriggerService, never()).fireWithInput(any(), anyString());
    }

    @Test
    void aDisabledTriggerIsOnlyDisclosedToCallersHoldingTheSecret() {
        trigger.setEnabled(0);
        Request forged = signed("not-the-right-secret-0123456789abcdef", BODY, Instant.now());
        assertRejected(() -> accept(forged), ErrorCode.AGENT_TRIGGER_WEBHOOK_UNAUTHORIZED);

        Request genuine = signed(SECRET, BODY, Instant.now());
        assertRejected(() -> accept(genuine), ErrorCode.AGENT_TRIGGER_WEBHOOK_DISABLED);
        verify(agentTriggerService, never()).fireWithInput(any(), anyString());
    }

    @Test
    void aTriggerWhoseTenantIsNoLongerUsableIsRejected() {
        TenantState state = new TenantState();
        state.setTenantId(3L);
        state.setEnabled(false);
        when(redisCacheManager.getTenantState(3L)).thenReturn(IdentitySnapshotCodec.write(state));

        Request request = signed(SECRET, BODY, Instant.now());
        assertRejected(() -> accept(request), ErrorCode.AGENT_TRIGGER_WEBHOOK_DISABLED);
        verify(agentTriggerService, never()).fireWithInput(any(), anyString());
    }

    @Test
    void rateLimitingHappensBeforeSignatureVerificationAndProtectsTheTrigger() {
        properties.getWebhook().setRateLimitPerMinute(2);
        when(redisCacheManager.incrementAndGetWithExpire(anyString(), eq(Duration.ofMinutes(1)))).thenReturn(3L);

        assertRejected(() -> service.accept(TOKEN, "1", "nonce-12345", "sha256=x", BODY, Map.of(), "10.0.0.9"),
                ErrorCode.AGENT_TRIGGER_WEBHOOK_RATE_LIMITED);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(redisCacheManager).incrementAndGetWithExpire(key.capture(), eq(Duration.ofMinutes(1)));
        assertThat(key.getValue()).isEqualTo("lumina:trigger:webhook:rate:11:10.0.0.9");
        verify(redisCacheManager, never()).setIfAbsent(anyString(), any(), any());
        verify(agentTriggerService, never()).fireWithInput(any(), anyString());
    }

    @Test
    void aTriggerWithoutASecretRejectsEverything() {
        trigger.setWebhookSecretEnc(null);
        Request request = signed(SECRET, BODY, Instant.now());

        assertRejected(() -> accept(request), ErrorCode.AGENT_TRIGGER_WEBHOOK_UNAUTHORIZED);
        verify(agentTriggerService, never()).fireWithInput(any(), anyString());
    }

    // ==================== 辅助 ====================

    private String accept(Request request) {
        return service.accept(TOKEN, request.timestamp(), request.nonce(), request.signature(), BODY,
                Map.of("x-event", "deploy"), "10.0.0.1");
    }

    private static void assertRejected(Runnable call, ErrorCode expected) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(expected);
    }

    private record Request(String timestamp, String nonce, String signature) {
    }

    private static Request signed(String secret, byte[] body, Instant timestamp) {
        String ts = String.valueOf(timestamp.getEpochSecond());
        String nonce = "nonce-" + java.util.UUID.randomUUID().toString().replace("-", "");
        return new Request(ts, nonce, WebhookSignatureVerifier.sign(secret, ts, nonce, body));
    }
}
