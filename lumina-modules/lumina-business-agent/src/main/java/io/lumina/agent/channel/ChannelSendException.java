package io.lumina.agent.channel;

/**
 * 回复消息发送失败（平台返回错误码或网络异常）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public class ChannelSendException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ChannelSendException(String message) {
        super(message);
    }

    public ChannelSendException(String message, Throwable cause) {
        super(message, cause);
    }
}
