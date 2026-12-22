package io.lumina.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 入站通道配置（lumina.channel.*）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@Component
@ConfigurationProperties(prefix = "lumina.channel")
public class InboundChannelProperties {

    /** 每通道每平台用户每分钟最大消息数（<=0 表示不限制） */
    private int rateLimitPerMinute = 20;

    /** 回调请求体上限（字节），超出直接拒绝，不读入内存 */
    private int maxBodyBytes = 64 * 1024;

    /** 入站用户文本上限（字符），超出截断后交给 Agent */
    private int maxMessageChars = 4000;

    /** 消息去重窗口（秒）：覆盖平台重试同一条消息的时间跨度 */
    private int seenTtlSeconds = 600;

    /** 绑定码有效期（秒） */
    private int bindCodeTtlSeconds = 600;

    /** 同一发送者连续输错绑定码的上限，超过后在一个绑定码有效期内拒绝再试 */
    private int bindMaxAttempts = 5;

    private final Worker worker = new Worker();

    @Data
    public static class Worker {

        private int corePoolSize = 8;

        private int maxPoolSize = 32;

        private int keepAliveSeconds = 60;

        private String threadNamePrefix = "channel-msg-";
    }
}
