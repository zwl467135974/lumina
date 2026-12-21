package io.lumina.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Agent 公开分享配置（lumina.share.*）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@Component
@ConfigurationProperties(prefix = "lumina.share")
public class AgentShareProperties {

    /** 公开分享对话限频：每分享每 IP 每分钟最大请求数（<=0 使用默认 20） */
    private int rateLimitPerMinute = 20;
}
