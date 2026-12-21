package io.lumina.notification.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 邮件通知渠道配置（lumina.notification.email.*）
 *
 * <p>EMAIL 渠道的 webhook 订阅里 {@code url} 存收件人邮箱地址，SMTP 服务器在全局配置里：
 * 未启用或未配置 {@code host} 时邮件渠道不发送（webhook 发送记录标记失败并写明原因）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@Component
@ConfigurationProperties(prefix = "lumina.notification.email")
public class NotificationMailProperties {

    /** 是否启用邮件渠道（默认关闭） */
    private boolean enabled = false;

    /** SMTP 服务器地址 */
    private String host = "";

    /** SMTP 端口（587 = STARTTLS，465 = SMTPS） */
    private int port = 587;

    /** SMTP 用户名（为空表示匿名发信） */
    private String username = "";

    /** SMTP 密码 */
    private String password = "";

    /** 发件人地址；为空时使用 username */
    private String from = "";

    /** 是否启用 STARTTLS */
    private boolean starttls = true;

    /** 是否启用 SMTPS（SSL 直连） */
    private boolean ssl = false;

    /** 连接超时（毫秒） */
    private int connectionTimeoutMs = 5000;

    /** 读写超时（毫秒） */
    private int timeoutMs = 10000;
}
