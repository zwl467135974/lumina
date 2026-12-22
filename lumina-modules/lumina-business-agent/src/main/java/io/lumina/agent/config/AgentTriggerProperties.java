package io.lumina.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Agent 触发器配置（lumina.trigger.*）
 *
 * <p>定时扫描开关与间隔仍由 {@code lumina.trigger.enabled} / {@code lumina.trigger.poll-interval-ms} 控制
 * （{@code AgentTriggerPoller} 直接读取）；这里承载 Webhook 入站的防护参数。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@Component
@ConfigurationProperties(prefix = "lumina.trigger")
public class AgentTriggerProperties {

    private final Webhook webhook = new Webhook();

    @Data
    public static class Webhook {

        /** 每个 Webhook 触发器每来源 IP 每分钟最大请求数（<=0 表示不限制） */
        private int rateLimitPerMinute = 60;

        /** 入站请求体上限（字节），超出直接拒绝，不读入内存 */
        private int maxBodyBytes = 64 * 1024;
    }
}
