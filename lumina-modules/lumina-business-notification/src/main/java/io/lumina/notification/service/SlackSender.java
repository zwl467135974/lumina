package io.lumina.notification.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lumina.framework.cache.RedisCacheManager;
import io.lumina.notification.event.NotificationEvent;
import io.lumina.notification.infrastructure.entity.WebhookDO;
import io.lumina.notification.infrastructure.mapper.WebhookMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Slack Incoming Webhook 发送器
 *
 * <p>webhook 订阅的 {@code url} 为 Slack Incoming Webhook 地址（{@code https://hooks.slack.com/services/...}，
 * 也兼容 Mattermost 等 Slack 兼容的入站 webhook）。消息体为 {@code {"text": "..."}}（mrkdwn 格式），
 * 响应 HTTP 200 且正文为 {@code ok} 才算成功。Redis 限频（20 条/分钟）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
public class SlackSender extends AbstractNotificationSender {

    /** 限频：20 条/分钟 */
    private static final int RATE_LIMIT_PER_MIN = 20;

    /** 限频计数 key 前缀 */
    private static final String RATE_KEY_PREFIX = "slack:rate:";

    /** 消息截断长度（Slack 单条消息上限远大于此，留足余量） */
    private static final int MAX_BODY_CHARS = 3000;

    private final ObjectMapper objectMapper;

    /**
     * HTTP 客户端（package-private 便于单测注入 mock）
     */
    HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public SlackSender(WebhookMapper webhookMapper, RedisCacheManager redisCacheManager, ObjectMapper objectMapper) {
        super(webhookMapper, redisCacheManager);
        this.objectMapper = objectMapper;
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
        return "Slack";
    }

    /**
     * 发送 Slack 消息并更新发送状态
     *
     * @param webhook webhook 订阅（url 为 Slack Incoming Webhook 地址）
     * @param event   通知事件
     * @return true 发送成功
     */
    public boolean send(WebhookDO webhook, NotificationEvent event) {
        String url = webhook.getUrl();
        if (!StringUtils.hasText(url) || !(url.startsWith("https://") || url.startsWith("http://"))) {
            log.warn("Slack webhook URL 不合法: {}", url);
            recordResult(webhook, false, "Slack webhook URL 不合法");
            return false;
        }
        if (!acquireRateQuota(url)) {
            log.warn("Slack webhook 触发限频（{}/min），本条丢弃: whId={}", RATE_LIMIT_PER_MIN, webhook.getId());
            return false;
        }
        boolean success = postToSlack(url, buildBody(event));
        recordResult(webhook, success, success ? null : "Slack 发送失败");
        return success;
    }

    /**
     * 构造消息体：mrkdwn 粗体标题 + 正文 + 类别/级别署名
     */
    String buildBody(NotificationEvent event) {
        String title = event.getTitle() != null ? event.getTitle() : "";
        String content = event.getContent() != null ? event.getContent() : "";
        String text = "*" + truncate(title, 150) + "*\n" + content
                + "\n_类别：" + event.getCategory() + " · 级别：" + event.getSeverity() + "_";
        ObjectNode node = objectMapper.createObjectNode();
        node.put("text", truncate(text, MAX_BODY_CHARS));
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception e) {
            return "{\"text\":\"" + truncate(text, MAX_BODY_CHARS).replace("\\", "\\\\").replace("\"", "\\\"")
                    .replace("\n", "\\n") + "\"}";
        }
    }

    private boolean postToSlack(String url, String body) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                log.warn("Slack webhook 返回非 200: status={}, body={}",
                        response.statusCode(), truncate(response.body(), 200));
                return false;
            }
            String responseBody = response.body() != null ? response.body().trim() : "";
            if (!"ok".equalsIgnoreCase(responseBody)) {
                log.warn("Slack webhook 响应异常: {}", truncate(responseBody, 200));
                return false;
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Slack 发送被中断");
            return false;
        } catch (Exception e) {
            log.warn("Slack 发送失败: {}", e.getMessage());
            return false;
        }
    }
}
