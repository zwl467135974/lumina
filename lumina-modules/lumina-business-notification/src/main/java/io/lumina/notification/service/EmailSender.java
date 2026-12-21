package io.lumina.notification.service;

import io.lumina.framework.cache.RedisCacheManager;
import io.lumina.notification.config.NotificationMailProperties;
import io.lumina.notification.event.NotificationEvent;
import io.lumina.notification.infrastructure.entity.WebhookDO;
import io.lumina.notification.infrastructure.mapper.WebhookMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Properties;

/**
 * 邮件通知发送器
 *
 * <p>EMAIL 渠道的 webhook 订阅里 {@code url} 存收件人邮箱地址；SMTP 服务器来自
 * {@code lumina.notification.email.*}（见 {@link NotificationMailProperties}）。
 * 未启用或未配置 SMTP 时不发送，webhook 发送记录标记失败并写明原因。
 * Redis 限频（30 封/分钟，按收件人计数）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
public class EmailSender extends AbstractNotificationSender {

    /** 限频：30 封/分钟（按收件人） */
    private static final int RATE_LIMIT_PER_MIN = 30;

    /** 限频计数 key 前缀 */
    private static final String RATE_KEY_PREFIX = "email:rate:";

    /** 主题截断长度 */
    private static final int MAX_SUBJECT_CHARS = 150;

    /** 正文截断长度 */
    private static final int MAX_BODY_CHARS = 5000;

    /** 邮箱地址格式（宽松校验：非空、无空白、含 @ 与域名点） */
    private static final String EMAIL_PATTERN = "^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$";

    private final NotificationMailProperties properties;

    /**
     * 邮件发送器（package-private 便于单测注入 mock；未启用或未配置 SMTP 时为 null）
     */
    JavaMailSender mailSender;

    public EmailSender(WebhookMapper webhookMapper, RedisCacheManager redisCacheManager,
                       NotificationMailProperties properties) {
        super(webhookMapper, redisCacheManager);
        this.properties = properties;
        this.mailSender = configured() ? buildMailSender(properties) : null;
    }

    @Override
    protected int rateLimitPerWindow() {
        return RATE_LIMIT_PER_MIN;
    }

    @Override
    protected String rateKeyPrefix() {
        return RATE_KEY_PREFIX;
    }

    @Override
    protected String channelName() {
        return "邮件";
    }

    /**
     * 发送邮件通知并更新发送状态
     *
     * @param webhook webhook 订阅（url 为收件人邮箱地址）
     * @param event   通知事件
     * @return true 发送成功
     */
    public boolean send(WebhookDO webhook, NotificationEvent event) {
        String recipient = webhook.getUrl() != null ? webhook.getUrl().trim() : "";
        if (!isEmail(recipient)) {
            log.warn("邮件 webhook 收件人格式不正确: {}", webhook.getUrl());
            recordResult(webhook, false, "收件人邮箱格式不正确");
            return false;
        }
        JavaMailSender sender = mailSender();
        if (sender == null) {
            log.warn("邮件渠道未启用或未配置 SMTP（lumina.notification.email.*），跳过发送: whId={}", webhook.getId());
            recordResult(webhook, false, "邮件渠道未启用或未配置 SMTP（lumina.notification.email.*）");
            return false;
        }
        if (!acquireRateQuota(recipient)) {
            log.warn("邮件发送触发限频（{}/min），本条丢弃: whId={}", RATE_LIMIT_PER_MIN, webhook.getId());
            return false;
        }

        try {
            SimpleMailMessage message = new SimpleMailMessage();
            String from = StringUtils.hasText(properties.getFrom())
                    ? properties.getFrom().trim() : properties.getUsername();
            if (StringUtils.hasText(from)) {
                message.setFrom(from.trim());
            }
            message.setTo(recipient);
            String title = event.getTitle() != null ? event.getTitle() : "通知";
            message.setSubject("[Lumina] " + truncate(title, MAX_SUBJECT_CHARS));
            message.setText(buildBody(event));
            sender.send(message);
            recordResult(webhook, true, null);
            return true;
        } catch (Exception e) {
            log.warn("邮件发送失败 recipient={}: {}", recipient, e.getMessage());
            recordResult(webhook, false, truncate("邮件发送失败: " + e.getMessage(), 200));
            return false;
        }
    }

    /**
     * 正文：通知内容 + 类别 / 级别署名
     */
    String buildBody(NotificationEvent event) {
        String content = event.getContent() != null ? event.getContent() : "";
        String body = content + "\n\n—— Lumina 通知中心\n"
                + "类别：" + event.getCategory() + "　级别：" + event.getSeverity();
        return truncate(body, MAX_BODY_CHARS);
    }

    /**
     * 宽松校验邮箱地址格式
     */
    static boolean isEmail(String value) {
        return value != null && value.matches(EMAIL_PATTERN);
    }

    private boolean configured() {
        return properties.isEnabled() && StringUtils.hasText(properties.getHost());
    }

    private JavaMailSender mailSender() {
        if (mailSender == null && configured()) {
            mailSender = buildMailSender(properties);
        }
        return mailSender;
    }

    /**
     * 按配置构造 SMTP 发送器（UTF-8 默认编码；STARTTLS / SMTPS 互斥由配置决定）
     */
    static JavaMailSenderImpl buildMailSender(NotificationMailProperties p) {
        JavaMailSenderImpl impl = new JavaMailSenderImpl();
        impl.setHost(p.getHost().trim());
        impl.setPort(p.getPort());
        boolean hasAuth = StringUtils.hasText(p.getUsername());
        if (hasAuth) {
            impl.setUsername(p.getUsername());
            impl.setPassword(p.getPassword() != null ? p.getPassword() : "");
        }
        impl.setDefaultEncoding("UTF-8");
        Properties props = impl.getJavaMailProperties();
        props.put("mail.smtp.auth", String.valueOf(hasAuth));
        props.put("mail.smtp.starttls.enable", String.valueOf(p.isStarttls()));
        props.put("mail.smtp.ssl.enable", String.valueOf(p.isSsl()));
        props.put("mail.smtp.connectiontimeout", String.valueOf(p.getConnectionTimeoutMs()));
        props.put("mail.smtp.timeout", String.valueOf(p.getTimeoutMs()));
        props.put("mail.smtp.writetimeout", String.valueOf(p.getTimeoutMs()));
        return impl;
    }
}
