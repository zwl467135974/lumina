package io.lumina.notification.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.framework.cache.RedisCacheManager;
import io.lumina.notification.event.NotificationEvent;
import io.lumina.notification.infrastructure.entity.WebhookDO;
import io.lumina.notification.infrastructure.mapper.WebhookMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SlackSender 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class SlackSenderTest {

    @Mock
    private WebhookMapper webhookMapper;

    @Mock
    private RedisCacheManager redisCacheManager;

    @Mock
    private HttpClient httpClient;

    @Mock
    private HttpResponse<String> httpResponse;

    private SlackSender sender;

    private final NotificationEvent event = new NotificationEvent(
            1L, "TASK", "任务完成", "Agent 任务已完成", "ERROR", "agent_task", "t-1", 1L);

    @BeforeEach
    void setUp() {
        sender = new SlackSender(webhookMapper, redisCacheManager, new ObjectMapper());
        sender.httpClient = httpClient;
    }

    private WebhookDO webhook(String url) {
        WebhookDO webhook = new WebhookDO();
        webhook.setId(9L);
        webhook.setUrl(url);
        webhook.setChannel("SLACK");
        webhook.setFailCount(0);
        return webhook;
    }

    @Test
    void buildBodyIsSlackMrkdwnMessage() throws Exception {
        String body = sender.buildBody(event);

        var root = new ObjectMapper().readTree(body);
        assertThat(root.path("text").asText())
                .contains("*任务完成*")
                .contains("Agent 任务已完成")
                .contains("类别：TASK")
                .contains("级别：ERROR");
    }

    @Test
    void sendSucceedsWhenStatus200AndBodyOk() throws Exception {
        when(redisCacheManager.incrementAndGet(anyString())).thenReturn(1L);
        when(httpResponse.statusCode()).thenReturn(200);
        when(httpResponse.body()).thenReturn("ok");
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(httpResponse);

        boolean result = sender.send(webhook("https://hooks.slack.com/services/T00/B00/xxx"), event);

        assertThat(result).isTrue();
        verify(webhookMapper).updateStatus(eq(9L), eq("SUCCESS"), isNull(), eq(0), isNull());
        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(captor.capture(), any(HttpResponse.BodyHandler.class));
        assertThat(captor.getValue().uri().toString()).isEqualTo("https://hooks.slack.com/services/T00/B00/xxx");
    }

    @Test
    void non200ResponseFails() throws Exception {
        when(redisCacheManager.incrementAndGet(anyString())).thenReturn(1L);
        when(httpResponse.statusCode()).thenReturn(404);
        when(httpResponse.body()).thenReturn("no_service");
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(httpResponse);

        boolean result = sender.send(webhook("https://hooks.slack.com/services/T00/B00/xxx"), event);

        assertThat(result).isFalse();
        verify(webhookMapper).updateStatus(eq(9L), eq("FAILED"), contains("Slack 发送失败"), eq(1), isNull());
    }

    @Test
    void a200WithoutOkBodyFails() throws Exception {
        when(redisCacheManager.incrementAndGet(anyString())).thenReturn(1L);
        when(httpResponse.statusCode()).thenReturn(200);
        when(httpResponse.body()).thenReturn("invalid_payload");
        when(httpClient.send(any(), any(HttpResponse.BodyHandler.class))).thenReturn(httpResponse);

        assertThat(sender.send(webhook("https://hooks.slack.com/services/T00/B00/xxx"), event)).isFalse();
    }

    @Test
    void rateLimitedSendIsDroppedWithoutRecordingFailure() {
        when(redisCacheManager.incrementAndGet(anyString())).thenReturn(21L);

        boolean result = sender.send(webhook("https://hooks.slack.com/services/T00/B00/xxx"), event);

        assertThat(result).isFalse();
        verify(webhookMapper, never()).updateStatus(any(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    void invalidUrlIsRejected() {
        boolean result = sender.send(webhook("ftp://hooks.slack.com/x"), event);

        assertThat(result).isFalse();
        verify(webhookMapper).updateStatus(eq(9L), eq("FAILED"), contains("URL 不合法"), eq(1), isNull());
    }
}
