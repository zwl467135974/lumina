package io.lumina.framework.mq;

import io.lumina.framework.mq.ConsumerStartupState.ConsumerState;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

import java.util.List;
import java.util.stream.Collectors;

/**
 * RocketMQ 消费者健康指示器（{@code rocketmqConsumers}）
 *
 * <p>全部消费者已启动：{@code UP}，明细里列出每个消费者组。
 * 有消费者在后台重试：自定义状态 {@code DEGRADED}，明细里列出失败的消费者、尝试次数与最后错误。
 *
 * <p>为什么不用 {@code DOWN}：k8s 的存活 / 就绪探针看的是 {@code /actuator/health} 的聚合结果，
 * 一个组件 DOWN 会让整个应用被判为不健康而被重启或摘流——broker 故障时所有实例一起重启只会放大故障，
 * 而业务 HTTP 接口本身仍然可用。用 {@code DEGRADED}（不在 Spring Boot 的严重度排序里，聚合仍为 UP）
 * 保留探针可用性，同时让运维在 {@code /actuator/health} 与指标
 * {@code lumina_rocketmq_consumer_retrying} 上看到真实状态。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@RequiredArgsConstructor
public class RocketMQConsumerHealthIndicator implements HealthIndicator {

    /** 有消费者在重试时的自定义状态（聚合结果仍为 UP，避免探针把实例摘掉） */
    public static final String STATUS_DEGRADED = "DEGRADED";

    private final ConsumerStartupState state;

    @Override
    public Health health() {
        List<ConsumerState> retrying = state.retrying();
        if (retrying.isEmpty()) {
            List<String> consumers = state.snapshot().stream()
                    .map(s -> s.getConsumerGroup() + " (" + s.getTopic() + ")")
                    .collect(Collectors.toList());
            return Health.up().withDetail("consumers", consumers).build();
        }
        List<String> failed = retrying.stream()
                .map(s -> s.getConsumerGroup() + ": attempts=" + s.getAttempts() + ", error=" + s.getLastError())
                .collect(Collectors.toList());
        return Health.status(STATUS_DEGRADED)
                .withDetail("retryingConsumers", failed)
                .withDetail("hint", "消费者启动失败，应用未受影响，后台正在重试（日志关键字：RocketMQ 消费者）")
                .build();
    }
}
