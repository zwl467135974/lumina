package io.lumina.framework.mq;

import io.lumina.framework.mq.ConsumerStartupState.ConsumerState;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RocketMQConsumerHealthIndicator 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class RocketMQConsumerHealthIndicatorTest {

    private final ConsumerStartupState state = new ConsumerStartupState();

    private final RocketMQConsumerHealthIndicator indicator = new RocketMQConsumerHealthIndicator(state);

    @Test
    void upWhenEveryConsumerIsRunning() {
        state.markStarted("notificationConsumer", "lumina-notification-consumer", "TOPIC_NOTIFICATION");

        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails().get("consumers").toString())
                .contains("lumina-notification-consumer (TOPIC_NOTIFICATION)");
    }

    @Test
    void degradedWhenAConsumerIsStillRetrying() {
        state.markStarted("notificationConsumer", "lumina-notification-consumer", "TOPIC_NOTIFICATION");
        state.markRetrying("auditLogConsumer", "lumina-audit-log-consumer", "TOPIC_AUDIT_LOG", "connect to broker failed");
        state.markRetrying("auditLogConsumer", "lumina-audit-log-consumer", "TOPIC_AUDIT_LOG", "connect to broker failed");

        Health health = indicator.health();

        // 自定义状态而不是 DOWN：/actuator/health 的聚合结果保持 UP，探针不会把实例摘掉
        assertThat(health.getStatus()).isEqualTo(new Status(RocketMQConsumerHealthIndicator.STATUS_DEGRADED));
        assertThat(health.getDetails().get("retryingConsumers").toString())
                .contains("lumina-audit-log-consumer")
                .contains("attempts=2")
                .contains("connect to broker failed");
    }

    @Test
    void degradedStatusDoesNotCountAsDownInSpringBootsSeverityOrder() {
        // Spring Boot 的默认严重度排序只认识 DOWN / OUT_OF_SERVICE / UP / UNKNOWN：
        // DEGRADED 不在其中，聚合时不会把整体状态拉成 DOWN
        SimpleStatusAggregatorProbe probe = new SimpleStatusAggregatorProbe();
        assertThat(probe.aggregate(Status.UP, new Status(RocketMQConsumerHealthIndicator.STATUS_DEGRADED)))
                .isEqualTo(Status.UP);
    }

    /** 直接调用 Spring Boot 的聚合器，确认自定义状态对整体健康没有副作用 */
    private static final class SimpleStatusAggregatorProbe {
        Status aggregate(Status... statuses) {
            return new org.springframework.boot.actuate.health.SimpleStatusAggregator()
                    .getAggregateStatus(java.util.Set.of(statuses));
        }
    }

    @Test
    void retryingConsumersAreListedAfterASuccessfulRetry() {
        state.markRetrying("auditLogConsumer", "lumina-audit-log-consumer", "TOPIC_AUDIT_LOG", "connect failed");
        assertThat(indicator.health().getStatus().getCode()).isEqualTo("DEGRADED");

        state.markStarted("auditLogConsumer", "lumina-audit-log-consumer", "TOPIC_AUDIT_LOG");

        Health health = indicator.health();
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(((ConsumerState) state.snapshot().iterator().next()).getAttempts()).isEqualTo(1);
    }
}
