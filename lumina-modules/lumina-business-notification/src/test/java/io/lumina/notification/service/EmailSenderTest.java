package io.lumina.notification.service;

import io.lumina.framework.cache.RedisCacheManager;
import io.lumina.notification.config.NotificationMailProperties;
import io.lumina.notification.event.NotificationEvent;
import io.lumina.notification.infrastructure.entity.WebhookDO;
import io.lumina.notification.infrastructure.mapper.WebhookMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * EmailSender 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class EmailSenderTest {

    @Mock
    private WebhookMapper webhookMapper;

    @Mock
    private RedisCacheManager redisCacheManager;

    @Mock
    private JavaMailSender mailSender;

    private NotificationMailProperties properties;

    private EmailSender sender;

    @BeforeEach
    void setUp() {
        properties = new NotificationMailProperties();
        properties.setEnabled(true);
        properties.setHost("smtp.example.com");
        properties.setPort(587);
        properties.setFrom("noreply@lumina.dev");
        sender = new EmailSender(webhookMapper, redisCacheManager, properties);
        sender.mailSender = mailSender;
    }

    private NotificationEvent event() {
        return new NotificationEvent(1L, "TASK", "任务完成", "Agent 任务已完成", "ERROR", "agent_task", "t-1", 1L);
    }

    private WebhookDO webhook(String url) {
        WebhookDO webhook = new WebhookDO();
        webhook.setId(7L);
        webhook.setUrl(url);
        webhook.setChannel("EMAIL");
        webhook.setFailCount(0);
        return webhook;
    }

    @Test
    void sendsMailToTheWebhookAddressAndRecordsSuccess() {
        when(redisCacheManager.incrementAndGet("email:rate:ops@example.com")).thenReturn(1L);

        boolean ok = sender.send(webhook("ops@example.com"), event());

        assertThat(ok).isTrue();
        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        SimpleMailMessage message = captor.getValue();
        assertThat(message.getTo()).containsExactly("ops@example.com");
        assertThat(message.getFrom()).isEqualTo("noreply@lumina.dev");
        assertThat(message.getSubject()).isEqualTo("[Lumina] 任务完成");
        assertThat(message.getText()).contains("Agent 任务已完成").contains("类别：TASK").contains("级别：ERROR");
        verify(webhookMapper).updateStatus(eq(7L), eq("SUCCESS"), isNull(), eq(0), isNull());
    }

    @Test
    void invalidRecipientIsRejectedAndRecordedAsFailure() {
        boolean ok = sender.send(webhook("not-an-email"), event());

        assertThat(ok).isFalse();
        verify(webhookMapper).updateStatus(eq(7L), eq("FAILED"), contains("收件人邮箱格式不正确"), eq(1), isNull());
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }

    @Test
    void unconfiguredChannelIsReportedAsUnavailable() {
        properties.setEnabled(false);
        EmailSender disabled = new EmailSender(webhookMapper, redisCacheManager, properties);

        boolean ok = disabled.send(webhook("ops@example.com"), event());

        assertThat(ok).isFalse();
        verify(webhookMapper).updateStatus(eq(7L), eq("FAILED"), contains("未启用"), eq(1), isNull());
    }

    @Test
    void mailFailureIsRecordedAsFailure() {
        when(redisCacheManager.incrementAndGet(anyString())).thenReturn(1L);
        doThrow(new MailSendException("SMTP connect failed")).when(mailSender).send(any(SimpleMailMessage.class));

        boolean ok = sender.send(webhook("ops@example.com"), event());

        assertThat(ok).isFalse();
        verify(webhookMapper).updateStatus(eq(7L), eq("FAILED"), contains("SMTP connect failed"), eq(1), isNull());
    }

    @Test
    void rateLimitedSendIsDroppedWithoutRecordingFailure() {
        when(redisCacheManager.incrementAndGet(anyString())).thenReturn(31L);

        boolean ok = sender.send(webhook("ops@example.com"), event());

        assertThat(ok).isFalse();
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
        verify(webhookMapper, never()).updateStatus(any(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    void fromFallsBackToUsernameWhenNotConfigured() {
        properties.setFrom("");
        properties.setUsername("bot@lumina.dev");
        when(redisCacheManager.incrementAndGet(anyString())).thenReturn(1L);

        sender.send(webhook("ops@example.com"), event());

        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        assertThat(captor.getValue().getFrom()).isEqualTo("bot@lumina.dev");
    }

    @Test
    void emailValidationIsLenientButRejectsObviousGarbage() {
        assertThat(EmailSender.isEmail("ops@example.com")).isTrue();
        assertThat(EmailSender.isEmail("a.b+c@sub.example.cn")).isTrue();
        assertThat(EmailSender.isEmail("no-at-sign.example.com")).isFalse();
        assertThat(EmailSender.isEmail("two words@example.com")).isFalse();
        assertThat(EmailSender.isEmail("")).isFalse();
        assertThat(EmailSender.isEmail(null)).isFalse();
    }

    @Test
    void buildMailSenderAppliesSmtpSettings() {
        JavaMailSenderImpl impl = (JavaMailSenderImpl) EmailSender.buildMailSender(properties);

        assertThat(impl.getHost()).isEqualTo("smtp.example.com");
        assertThat(impl.getPort()).isEqualTo(587);
        assertThat(impl.getJavaMailProperties().get("mail.smtp.starttls.enable")).isEqualTo("true");
        assertThat(impl.getJavaMailProperties().get("mail.smtp.ssl.enable")).isEqualTo("false");
        assertThat(impl.getJavaMailProperties().get("mail.smtp.auth")).isEqualTo("false");
        assertThat(impl.getDefaultEncoding()).isEqualTo("UTF-8");
    }
}
