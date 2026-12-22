package io.lumina.agent.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 入站通道线程池
 *
 * <p>回调线程只负责验签、去重、入队并立即应答平台（企微 5 秒、飞书 3 秒内必须应答），Agent 执行在独立线程池。
 * 队列容量为 0 + AbortPolicy：线程不够时立刻拒绝而不是让回调线程自己去跑——回调线程被占住会让平台判定超时并重发。
 *
 * <p>Bean 的声明类型保持为 {@link Executor}（与 auditExecutor / agentTaskExecutor / webhookExecutor 一致）：
 * 声明成 {@link ThreadPoolTaskExecutor} 会让 Spring Boot 认为已有 TaskExecutor 而不再创建默认的
 * {@code applicationTaskExecutor}，Flowable 的流程引擎配置按名字强依赖它，应用会起不来。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Configuration
public class InboundChannelConfig {

    @Bean("channelExecutor")
    public Executor channelExecutor(InboundChannelProperties properties) {
        InboundChannelProperties.Worker config = properties.getWorker();
        int core = Math.max(1, config.getCorePoolSize());
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(core);
        executor.setMaxPoolSize(Math.max(core, config.getMaxPoolSize()));
        executor.setQueueCapacity(0);
        executor.setKeepAliveSeconds(Math.max(1, config.getKeepAliveSeconds()));
        executor.setThreadNamePrefix(config.getThreadNamePrefix());
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();
        log.info("入站通道线程池初始化完成: core={}, max={}, queue=0", core, Math.max(core, config.getMaxPoolSize()));
        return executor;
    }
}
