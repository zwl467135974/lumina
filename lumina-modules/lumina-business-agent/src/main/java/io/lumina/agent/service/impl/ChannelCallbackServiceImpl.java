package io.lumina.agent.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import io.lumina.agent.channel.ChannelCallback;
import io.lumina.agent.channel.ChannelCallbackResult;
import io.lumina.agent.channel.ChannelResponse;
import io.lumina.agent.channel.InboundChannel;
import io.lumina.agent.channel.InboundChannelRegistry;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import io.lumina.agent.service.ChannelCallbackService;
import io.lumina.agent.service.InboundChannelService;
import io.lumina.agent.service.InboundMessageDispatcher;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentitySnapshotCodec;
import io.lumina.common.identity.TenantState;
import io.lumina.framework.cache.RedisCacheManager;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * IM 平台回调入口服务实现
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChannelCallbackServiceImpl implements ChannelCallbackService {

    static final String METRIC_CALLBACK = "agent.channel.callback";

    private final InboundChannelRegistry registry;

    private final InboundChannelService channelService;

    private final InboundMessageDispatcher dispatcher;

    private final RedisCacheManager redisCacheManager;

    private final ObjectProvider<MeterRegistry> meterRegistry;

    @Override
    public ChannelResponse handle(String channelType, String callbackToken, ChannelCallback callback) {
        String type = InboundChannelRegistry.normalize(channelType);
        InboundChannel adapter = registry.find(type)
                .orElseThrow(() -> new BusinessException(ErrorCode.CHANNEL_NOT_FOUND, "通道不存在或回调地址已失效"));
        InboundChannelDO channel = channelService.locateByCallbackToken(type, callbackToken);
        if (channel == null) {
            log.warn("IM 回调指向不存在的通道: type={}", type);
            throw new BusinessException(ErrorCode.CHANNEL_NOT_FOUND, "通道不存在或回调地址已失效");
        }

        JsonNode secrets = channelService.decryptSecrets(channel);
        ChannelCallbackResult result;
        try {
            result = adapter.parse(callback, secrets);
        } catch (Exception e) {
            log.error("IM 回调解析异常: channelId={}, type={}", channel.getId(), type, e);
            record(type, "error");
            throw new BusinessException(ErrorCode.CHANNEL_CALLBACK_REJECTED);
        }
        if (result instanceof ChannelCallbackResult.Rejected rejected) {
            log.warn("IM 回调校验失败: channelId={}, type={}, reason={}", channel.getId(), type, rejected.reason());
            record(type, "rejected");
            // 详细原因只进日志：对外统一口径，不帮攻击者定位是签名、时间戳还是解密失败
            throw new BusinessException(rejected.errorCode());
        }
        // 验签通过后才看启用状态：未认证的调用方不应探知通道是否停用
        requireEnabled(channel);

        return switch (result) {
            case ChannelCallbackResult.Challenge challenge -> {
                log.info("IM 回调地址验证通过: channelId={}, type={}", channel.getId(), type);
                record(type, "challenge");
                yield challenge.response();
            }
            case ChannelCallbackResult.Ignored ignored -> {
                log.debug("IM 回调无需处理: channelId={}, type={}, reason={}", channel.getId(), type, ignored.reason());
                record(type, "ignored");
                yield adapter.ack();
            }
            case ChannelCallbackResult.Messages messages -> {
                dispatcher.dispatch(channel, adapter, secrets, messages.messages());
                log.info("IM 回调已受理: channelId={}, type={}, messages={}", channel.getId(), type,
                        messages.messages().size());
                record(type, "accepted");
                yield adapter.ack();
            }
            case ChannelCallbackResult.Rejected ignored -> throw new IllegalStateException("unreachable");
        };
    }

    private void requireEnabled(InboundChannelDO channel) {
        if (!channel.enabledNow()) {
            throw new BusinessException(ErrorCode.CHANNEL_DISABLED);
        }
        TenantState tenantState = IdentitySnapshotCodec.read(
                redisCacheManager.getTenantState(channel.getTenantId()), TenantState.class);
        if (tenantState != null && !tenantState.isUsableAt(Instant.now().getEpochSecond())) {
            throw new BusinessException(ErrorCode.CHANNEL_DISABLED, "通道所属租户不可用");
        }
    }

    private void record(String type, String result) {
        MeterRegistry registry = meterRegistry.getIfAvailable();
        if (registry != null) {
            registry.counter(METRIC_CALLBACK, "type", type, "result", result).increment();
        }
    }
}
