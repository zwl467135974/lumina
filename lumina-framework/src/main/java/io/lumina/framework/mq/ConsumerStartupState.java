package io.lumina.framework.mq;

import lombok.Data;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * RocketMQ 消费者启动状态
 *
 * <p>记录每个监听器的启动结果：{@link Status#STARTED} 或 {@link Status#RETRYING}
 * （启动时 broker / name-server 不可用，应用继续启动、后台重试）。健康检查与指标都读这份状态，
 * 启动失败的消费者不会悄无声息地"活着但不干活"。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public class ConsumerStartupState {

    public enum Status {
        /** 已启动 */
        STARTED,
        /** 启动失败，正在后台重试 */
        RETRYING
    }

    @Data
    public static class ConsumerState {
        private String beanName;
        private String consumerGroup;
        private String topic;
        private Status status;
        /** 失败次数（含首次启动失败） */
        private int attempts;
        private String lastError;
        private long lastAttemptAt;
        private long startedAt;
    }

    private final Map<String, ConsumerState> states = new ConcurrentHashMap<>();

    /**
     * 消费者已成功启动
     */
    public void markStarted(String beanName, String consumerGroup, String topic) {
        long now = System.currentTimeMillis();
        states.compute(beanName, (key, existing) -> {
            ConsumerState state = existing != null ? existing : newState(beanName, consumerGroup, topic);
            state.setConsumerGroup(consumerGroup);
            state.setTopic(topic);
            state.setStatus(Status.STARTED);
            state.setLastError(null);
            state.setLastAttemptAt(now);
            state.setStartedAt(now);
            return state;
        });
    }

    /**
     * 消费者启动失败，等待后台重试
     */
    public void markRetrying(String beanName, String consumerGroup, String topic, String error) {
        long now = System.currentTimeMillis();
        states.compute(beanName, (key, existing) -> {
            ConsumerState state = existing != null ? existing : newState(beanName, consumerGroup, topic);
            state.setConsumerGroup(consumerGroup);
            state.setTopic(topic);
            state.setStatus(Status.RETRYING);
            state.setAttempts(state.getAttempts() + 1);
            state.setLastError(error);
            state.setLastAttemptAt(now);
            return state;
        });
    }

    /** 全部监听器的状态快照 */
    public Collection<ConsumerState> snapshot() {
        return List.copyOf(states.values());
    }

    /** 仍在重试中的监听器 */
    public List<ConsumerState> retrying() {
        return states.values().stream()
                .filter(state -> state.getStatus() == Status.RETRYING)
                .collect(Collectors.toList());
    }

    /** 仍在重试中的监听器数量（指标用） */
    public int retryingCount() {
        return (int) states.values().stream().filter(state -> state.getStatus() == Status.RETRYING).count();
    }

    private static ConsumerState newState(String beanName, String consumerGroup, String topic) {
        ConsumerState state = new ConsumerState();
        state.setBeanName(beanName);
        state.setConsumerGroup(consumerGroup);
        state.setTopic(topic);
        return state;
    }
}
