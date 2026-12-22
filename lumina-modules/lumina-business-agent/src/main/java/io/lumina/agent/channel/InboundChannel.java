package io.lumina.agent.channel;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Set;

/**
 * 入站通道 SPI：一个接口，每个 IM 平台一个实现
 *
 * <p>适配器只做"协议翻译"：验签解密（{@link #parse}）、应答格式（{@link #ack}）、回复（{@link #send}）、
 * 凭据校验（{@link #validateSecrets} / {@link #verify}）。身份绑定、会话映射、限频、转 Agent 执行
 * 都在调度器里，与平台无关。新增平台 = 新增一个 Spring 管理的实现，不改调度器。
 *
 * <p>约定：
 * <ul>
 *   <li>平台凭据以 JSON 对象传递（库里是密文，入口处解密一次）；任何异常信息里不得带出凭据明文</li>
 *   <li>{@link #parse} 必须先验签再解密再读字段：验签失败返回 {@link ChannelCallbackResult.Rejected}，
 *       不得返回任何可被用来探测配置的内容</li>
 *   <li>{@link #send} 只做一次尝试，失败抛 {@link ChannelSendException}；分片由调度器负责</li>
 * </ul>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface InboundChannel {

    /** 通道类型标识（与 {@code lumina_inbound_channel.channel_type} 一致） */
    String type();

    /** 必填的平台凭据键 */
    Set<String> requiredSecretKeys();

    /** 选填的平台凭据键（不在必填 ∪ 选填里的键一律拒绝，防拼写错误） */
    Set<String> optionalSecretKeys();

    /**
     * 校验凭据格式（不发网络请求）
     *
     * @return 问题列表，空表示通过
     */
    List<String> validateSecrets(JsonNode secrets);

    /**
     * 校验并解析一次平台回调
     */
    ChannelCallbackResult parse(ChannelCallback callback, JsonNode secrets);

    /** 收到消息后立刻回给平台的应答（平台的回调应答格式，不是给用户的消息） */
    ChannelResponse ack();

    /**
     * 把一段文本回复给发送者
     *
     * @param text 不超过 {@link #maxMessageChars()} 的一段文本
     * @throws ChannelSendException 平台返回错误或网络异常
     */
    void send(JsonNode secrets, InboundMessage message, String text);

    /**
     * 调用平台接口验证凭据可用（管理台"验证凭据"用）
     */
    ChannelVerifyResult verify(JsonNode secrets);

    /** 单条回复的最大字符数（超过由调度器分片） */
    int maxMessageChars();
}
