package io.lumina.agent.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.channel.ChannelCallback;
import io.lumina.agent.channel.ChannelCallbackResult;
import io.lumina.agent.channel.ChannelResponse;
import io.lumina.agent.channel.InboundChannel;
import io.lumina.agent.channel.InboundChannelRegistry;
import io.lumina.agent.channel.InboundMessage;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.agent.service.InboundChannelService;
import io.lumina.agent.service.InboundMessageDispatcher;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentitySnapshotCodec;
import io.lumina.common.identity.TenantState;
import io.lumina.framework.cache.RedisCacheManager;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * ChannelCallbackServiceImpl 单元测试
 *
 * <p>固定住校验顺序：未知类型 / 标识 404（不做任何后续工作）、验签失败 401、停用与租户不可用 409 只在
 * 验签通过后才披露；握手验证原样应答；合法消息去重入队后按平台格式应答。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ChannelCallbackServiceImplTest {

    private static final String TOKEN = "tok_0123456789abcdefghijklmnopqrstuvwxyzABCDEFG";

    @Mock
    private InboundChannelService channelService;

    @Mock
    private InboundMessageDispatcher dispatcher;

    @Mock
    private RedisCacheManager redisCacheManager;

    @Mock
    private InboundChannel adapter;

    @Mock
    private InboundChannel dingTalk;

    private JsonNode secrets;

    private ChannelCallbackServiceImpl service;

    private InboundChannelDO channel;

    private ChannelCallback callback;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        secrets = new ObjectMapper().readTree("{\"appSecret\":\"s\"}");
        when(adapter.type()).thenReturn("WECOM");
        when(dingTalk.type()).thenReturn("DINGTALK");
        service = new ChannelCallbackServiceImpl(new InboundChannelRegistry(List.of(adapter, dingTalk)), channelService,
                dispatcher, redisCacheManager, (ObjectProvider<MeterRegistry>) mock(ObjectProvider.class));
        channel = new InboundChannelDO();
        channel.setId(9L);
        channel.setTenantId(3L);
        channel.setChannelType("WECOM");
        channel.setEnabled(1);
        callback = new ChannelCallback("POST", Map.of("msg_signature", "s"), Map.of(), "<xml/>".getBytes(StandardCharsets.UTF_8));
        when(adapter.ack()).thenReturn(ChannelResponse.text("success"));
        when(channelService.locateByCallbackToken("WECOM", TOKEN)).thenReturn(channel);
        when(channelService.decryptSecrets(channel)).thenReturn(secrets);
    }

    private static ChannelCallbackResult.Rejected rejected() {
        return new ChannelCallbackResult.Rejected(ErrorCode.CHANNEL_CALLBACK_REJECTED, "签名不匹配");
    }

    private static ChannelCallbackResult.Messages messages() {
        return new ChannelCallbackResult.Messages(List.of(new InboundMessage("m1", "u1", "", "c1", false, "你好",
                Instant.now(), "u1")));
    }

    @Test
    void unknownTypeOrTokenIsNotFoundBeforeAnyOtherWork() {
        assertThatThrownBy(() -> service.handle("TEAMS", TOKEN, callback))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.CHANNEL_NOT_FOUND);

        when(channelService.locateByCallbackToken("WECOM", "unknown")).thenReturn(null);
        assertThatThrownBy(() -> service.handle("wecom", "unknown", callback))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.CHANNEL_NOT_FOUND);

        verifyNoInteractions(dispatcher);
        verify(adapter, never()).parse(any(), any());
        verify(channelService, never()).decryptSecrets(any());
    }

    @Test
    void typeInTheUrlIsCaseInsensitiveButMustMatchTheChannel() {
        when(adapter.parse(any(), eq(secrets))).thenReturn(messages());

        assertThat(service.handle("weCom", TOKEN, callback).body()).isEqualTo("success");

        // 地址里的类型与通道不符：定位不到，不让另一类适配器去解析这段回调
        assertThatThrownBy(() -> service.handle("dingtalk", TOKEN, callback))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode()).isEqualTo(ErrorCode.CHANNEL_NOT_FOUND);
        verify(dingTalk, never()).parse(any(), any());
    }

    @Test
    void aRejectedSignatureIsUnauthorizedAndNeverDispatched() {
        when(adapter.parse(any(), any())).thenReturn(rejected());

        BusinessException error = (BusinessException) assertThrows(service, callback);

        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.CHANNEL_CALLBACK_REJECTED);
        assertThat(error.getCode()).isEqualTo(401);
        // 详细原因只进日志，不回给调用方
        assertThat(error.getMessage()).doesNotContain("签名不匹配");
        verifyNoInteractions(dispatcher);
    }

    @Test
    void adapterCrashIsReportedAsRejected() {
        when(adapter.parse(any(), any())).thenThrow(new IllegalStateException("bug"));

        assertThat(assertThrows(service, callback).getErrorCode()).isEqualTo(ErrorCode.CHANNEL_CALLBACK_REJECTED);
        verifyNoInteractions(dispatcher);
    }

    @Test
    void disabledOrUnusableTenantIsConflictButOnlyAfterAuthentication() {
        channel.setEnabled(0);
        when(adapter.parse(any(), any())).thenReturn(messages());

        assertThat(assertThrows(service, callback).getErrorCode()).isEqualTo(ErrorCode.CHANNEL_DISABLED);

        // 验签失败时仍然是 401：不向未认证方披露通道状态
        when(adapter.parse(any(), any())).thenReturn(rejected());
        assertThat(assertThrows(service, callback).getErrorCode()).isEqualTo(ErrorCode.CHANNEL_CALLBACK_REJECTED);

        channel.setEnabled(1);
        when(adapter.parse(any(), any())).thenReturn(messages());
        TenantState expired = new TenantState();
        expired.setTenantId(3L);
        expired.setEnabled(true);
        expired.setExpireTime(Instant.now().getEpochSecond() - 60);
        when(redisCacheManager.getTenantState(3L)).thenReturn(IdentitySnapshotCodec.write(expired));
        assertThat(assertThrows(service, callback).getErrorCode()).isEqualTo(ErrorCode.CHANNEL_DISABLED);

        verifyNoInteractions(dispatcher);
    }

    @Test
    void challengeResponsesArePassedThroughVerbatim() {
        ChannelResponse challenge = ChannelResponse.json("{\"challenge\":\"abc\"}");
        when(adapter.parse(any(), any())).thenReturn(new ChannelCallbackResult.Challenge(challenge));

        ChannelResponse response = service.handle("WECOM", TOKEN, callback);

        assertThat(response).isSameAs(challenge);
        verifyNoInteractions(dispatcher);
    }

    @Test
    void ignoredCallbacksAreAcknowledgedWithoutDispatching() {
        when(adapter.parse(any(), any())).thenReturn(new ChannelCallbackResult.Ignored("群聊未 @"));

        assertThat(service.handle("WECOM", TOKEN, callback).body()).isEqualTo("success");

        verifyNoInteractions(dispatcher);
    }

    @Test
    void authenticatedMessagesAreDispatchedThenAcknowledged() {
        ChannelCallbackResult.Messages messages = messages();
        when(adapter.parse(any(), any())).thenReturn(messages);

        ChannelResponse response = service.handle("WECOM", TOKEN, callback);

        assertThat(response).isSameAs(adapter.ack());
        verify(dispatcher).dispatch(channel, adapter, secrets, messages.messages());
    }

    private BusinessException assertThrows(ChannelCallbackServiceImpl target, ChannelCallback cb) {
        try {
            target.handle("WECOM", TOKEN, cb);
        } catch (BusinessException e) {
            return e;
        }
        throw new AssertionError("expected BusinessException");
    }
}
