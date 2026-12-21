package io.lumina.framework.mq;

import org.apache.rocketmq.spring.annotation.RocketMQMessageListenerBeanPostProcessor;
import org.apache.rocketmq.spring.support.RocketMQMessageListenerContainerRegistrar;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * ResilientRocketMQConfiguration 单元测试
 *
 * <p>只在 RocketMQ 真正启用时替换 starter 的监听器后处理器；单体模式（排除 RocketMQAutoConfiguration）
 * 与未配置 name-server 的场景下完全不介入。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ResilientRocketMQConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ResilientRocketMQConfiguration.class);

    private static RocketMQMessageListenerContainerRegistrar mockRegistrar() {
        return mock(RocketMQMessageListenerContainerRegistrar.class);
    }

    @Test
    void activeWhenRocketMQIsConfiguredAndExposesStateHealthAndMetrics() {
        runner.withBean(RocketMQMessageListenerContainerRegistrar.class, ResilientRocketMQConfigurationTest::mockRegistrar)
                .withPropertyValues("rocketmq.name-server=127.0.0.1:9876")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ConsumerStartupState.class);
                    assertThat(context.getBean("rocketMQConsumerHealthIndicator", HealthIndicator.class)).isNotNull();
                    assertThat(context).hasBean("rocketMQConsumerMetrics");
                });
    }

    @Test
    void inactiveWithoutANameServer() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ConsumerStartupState.class);
            assertThat(context).doesNotHaveBean(RocketMQMessageListenerBeanPostProcessor.class);
        });
    }

    @Test
    void inactiveWhenTheStarterIsExcludedAsInStandaloneMode() {
        runner.withBean(RocketMQMessageListenerContainerRegistrar.class, ResilientRocketMQConfigurationTest::mockRegistrar)
                .withPropertyValues(
                        "rocketmq.name-server=localhost:9876",
                        "spring.autoconfigure.exclude[0]=org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(ConsumerStartupState.class);
                    assertThat(context).doesNotHaveBean(RocketMQMessageListenerBeanPostProcessor.class);
                });
    }
}
