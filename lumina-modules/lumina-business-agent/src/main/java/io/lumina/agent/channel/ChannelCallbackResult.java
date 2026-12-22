package io.lumina.agent.channel;

import io.lumina.common.core.ErrorCode;

import java.util.List;

/**
 * 一次平台回调的解析结果
 *
 * <p>四种互斥结果：
 * <ul>
 *   <li>{@link Challenge}——平台在配置回调地址时的握手验证，把响应原样返回即可</li>
 *   <li>{@link Messages}——验签解密通过，解析出 0..n 条用户消息</li>
 *   <li>{@link Ignored}——请求合法但不需处理（非文本消息、群聊未 @ 机器人、机器人自己的消息），
 *       按成功应答，避免平台无谓重试</li>
 *   <li>{@link Rejected}——验签 / 解密失败，来源不可信</li>
 * </ul>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public sealed interface ChannelCallbackResult {

    record Challenge(ChannelResponse response) implements ChannelCallbackResult {
    }

    record Messages(List<InboundMessage> messages) implements ChannelCallbackResult {
        public Messages {
            messages = messages == null ? List.of() : List.copyOf(messages);
        }
    }

    record Ignored(String reason) implements ChannelCallbackResult {
    }

    record Rejected(ErrorCode errorCode, String reason) implements ChannelCallbackResult {
    }
}
