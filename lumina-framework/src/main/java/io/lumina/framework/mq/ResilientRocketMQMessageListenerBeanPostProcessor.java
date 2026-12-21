package io.lumina.framework.mq;

import io.lumina.framework.mq.ConsumerStartupState.ConsumerState;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListenerBeanPostProcessor;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * RocketMQ 监听器后处理器（替代 starter 的 {@code RocketMQMessageListenerBeanPostProcessor}）
 *
 * <p>starter 2.3.0 在 {@code postProcessAfterInitialization} 里同步创建并启动消费容器，
 * 启动时 broker / name-server 不可用会抛出异常，直接让整个应用启动失败；而容器创建成功后如果
 * broker 中途宕机，消费者又可能"活着但不消费"，没有任何可观测信号。
 *
 * <p>这里保留 starter 的全部注册逻辑（通过继承复用），只把失败处理改为：
 * <ul>
 *   <li>消费者启动失败时记录错误、应用照常启动，监听器进入后台重试（10s 起步、60s 封顶的退避）</li>
 *   <li>重试复用 starter 自己的注册入口，成功后容器正常启动</li>
 *   <li>状态暴露给 {@link ConsumerStartupState}，由 {@link RocketMQConsumerHealthIndicator} 与指标上报</li>
 * </ul>
 *
 * <p>注册方式见 {@link ResilientRocketMQConfiguration}：以 starter 的 bean 名注册本类，
 * starter 的 {@code RocketMQListenerConfiguration} 检测到同名 bean 定义后不再注册它自己的后处理器。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
public class ResilientRocketMQMessageListenerBeanPostProcessor extends RocketMQMessageListenerBeanPostProcessor
        implements ApplicationContextAware, DisposableBean {

    /** 首次重试延迟 */
    static final long INITIAL_RETRY_DELAY_MS = 10_000L;

    /** 重试间隔上限 */
    static final long MAX_RETRY_DELAY_MS = 60_000L;

    private final Map<String, PendingListener> pending = new ConcurrentHashMap<>();

    private ApplicationContext applicationContext;

    private ConsumerStartupState state;

    private ScheduledExecutorService scheduler;

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        super.setApplicationContext(applicationContext);
        this.applicationContext = applicationContext;
    }

    @Override
    public void afterPropertiesSet() throws Exception {
        super.afterPropertiesSet();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "rocketmq-consumer-retry");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        RocketMQMessageListener annotation = resolveAnnotation(bean);
        if (annotation == null) {
            return super.postProcessAfterInitialization(bean, beanName);
        }
        try {
            Object result = super.postProcessAfterInitialization(bean, beanName);
            state().markStarted(beanName, annotation.consumerGroup(), annotation.topic());
            return result;
        } catch (RuntimeException e) {
            // broker / name-server 不可用：不中止应用启动，转入后台重试
            state().markRetrying(beanName, annotation.consumerGroup(), annotation.topic(), rootMessage(e));
            pending.put(beanName, new PendingListener(beanName, bean, annotation));
            log.error("RocketMQ 消费者启动失败，应用继续启动并在后台重试: bean={}, consumerGroup={}, topic={}, error={}",
                    beanName, annotation.consumerGroup(), annotation.topic(), rootMessage(e));
            scheduleRetry(beanName, INITIAL_RETRY_DELAY_MS);
            return bean;
        }
    }

    /**
     * 后台重试：上下文尚未刷新完成时先等待（避免与启动过程并发修改 bean 定义）
     */
    void retry(String beanName) {
        PendingListener listener = pending.get(beanName);
        if (listener == null) {
            return;
        }
        if (!isContextActive()) {
            scheduleRetry(beanName, 1_000L);
            return;
        }
        try {
            super.postProcessAfterInitialization(listener.bean, listener.beanName);
            pending.remove(beanName);
            state().markStarted(beanName, listener.annotation.consumerGroup(), listener.annotation.topic());
            log.info("RocketMQ 消费者后台重试成功: bean={}, consumerGroup={}, topic={}",
                    beanName, listener.annotation.consumerGroup(), listener.annotation.topic());
        } catch (RuntimeException e) {
            ConsumerState snapshot = state().retrying().stream()
                    .filter(s -> beanName.equals(s.getBeanName())).findFirst().orElse(null);
            int attempts = snapshot != null ? snapshot.getAttempts() : 1;
            long delay = nextDelay(attempts);
            state().markRetrying(beanName, listener.annotation.consumerGroup(), listener.annotation.topic(),
                    rootMessage(e));
            log.warn("RocketMQ 消费者后台重试失败（{}ms 后重试）: bean={}, consumerGroup={}, error={}",
                    delay, beanName, listener.annotation.consumerGroup(), rootMessage(e));
            scheduleRetry(beanName, delay);
        }
    }

    /** 退避：10s、20s、…、60s 封顶 */
    static long nextDelay(int failedAttempts) {
        return Math.min(MAX_RETRY_DELAY_MS, INITIAL_RETRY_DELAY_MS * Math.max(1, failedAttempts));
    }

    private void scheduleRetry(String beanName, long delayMs) {
        ScheduledExecutorService executor = scheduler;
        if (executor == null || executor.isShutdown()) {
            return;
        }
        executor.schedule(() -> {
            try {
                retry(beanName);
            } catch (RuntimeException e) {
                // 调度线程里的未预期异常不能杀掉重试线程
                log.error("RocketMQ 消费者重试调度异常: bean={}", beanName, e);
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private boolean isContextActive() {
        return applicationContext instanceof ConfigurableApplicationContext context && context.isActive();
    }

    private ConsumerStartupState state() {
        if (state == null) {
            state = applicationContext.getBean(ConsumerStartupState.class);
        }
        return state;
    }

    private static RocketMQMessageListener resolveAnnotation(Object bean) {
        return AopUtils.getTargetClass(bean).getAnnotation(RocketMQMessageListener.class);
    }

    private static String rootMessage(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return message != null ? message : cause.getClass().getSimpleName();
    }

    @Override
    public void destroy() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

    /** 等待重试的监听器 */
    private static final class PendingListener {
        private final String beanName;
        private final Object bean;
        private final RocketMQMessageListener annotation;

        private PendingListener(String beanName, Object bean, RocketMQMessageListener annotation) {
            this.beanName = beanName;
            this.bean = bean;
            this.annotation = annotation;
        }
    }
}
