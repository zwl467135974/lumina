package io.lumina.framework.mq;

import io.lumina.framework.mq.ConsumerStartupState.ConsumerState;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ConsumerStartupState 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ConsumerStartupStateTest {

    private final ConsumerStartupState state = new ConsumerStartupState();

    @Test
    void aStartedConsumerIsNotCountedAsRetrying() {
        state.markStarted("notificationConsumer", "lumina-notification-consumer", "TOPIC_NOTIFICATION");

        assertThat(state.retryingCount()).isZero();
        assertThat(state.retrying()).isEmpty();
        ConsumerState snapshot = state.snapshot().iterator().next();
        assertThat(snapshot.getStatus()).isEqualTo(ConsumerStartupState.Status.STARTED);
        assertThat(snapshot.getConsumerGroup()).isEqualTo("lumina-notification-consumer");
        assertThat(snapshot.getAttempts()).isZero();
        assertThat(snapshot.getStartedAt()).isPositive();
    }

    @Test
    void failuresAccumulateAttemptsAndKeepTheLastError() {
        state.markRetrying("auditLogConsumer", "lumina-audit-log-consumer", "TOPIC_AUDIT_LOG", "connect failed #1");
        state.markRetrying("auditLogConsumer", "lumina-audit-log-consumer", "TOPIC_AUDIT_LOG", "connect failed #2");

        assertThat(state.retryingCount()).isEqualTo(1);
        ConsumerState snapshot = state.retrying().get(0);
        assertThat(snapshot.getStatus()).isEqualTo(ConsumerStartupState.Status.RETRYING);
        assertThat(snapshot.getAttempts()).isEqualTo(2);
        assertThat(snapshot.getLastError()).isEqualTo("connect failed #2");
    }

    @Test
    void aSuccessfulRetryClearsTheRetryingState() {
        state.markRetrying("auditLogConsumer", "lumina-audit-log-consumer", "TOPIC_AUDIT_LOG", "connect failed");
        state.markStarted("auditLogConsumer", "lumina-audit-log-consumer", "TOPIC_AUDIT_LOG");

        assertThat(state.retryingCount()).isZero();
        ConsumerState snapshot = state.snapshot().iterator().next();
        assertThat(snapshot.getStatus()).isEqualTo(ConsumerStartupState.Status.STARTED);
        assertThat(snapshot.getLastError()).isNull();
        // 失败次数保留，便于排查"重试了几次才起来"
        assertThat(snapshot.getAttempts()).isEqualTo(1);
    }

    @Test
    void consumersAreTrackedIndependently() {
        state.markStarted("a", "group-a", "topic-a");
        state.markRetrying("b", "group-b", "topic-b", "broker down");

        assertThat(state.snapshot()).hasSize(2);
        assertThat(state.retryingCount()).isEqualTo(1);
        assertThat(state.retrying().get(0).getBeanName()).isEqualTo("b");
    }
}
