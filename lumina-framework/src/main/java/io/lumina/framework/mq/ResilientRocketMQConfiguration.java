package io.lumina.framework.mq;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.env.Environment;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * RocketMQ 消费者启动韧性配置
 *
 * <p>用 {@link ResilientRocketMQMessageListenerBeanPostProcessor} 取代 starter 的监听器后处理器：
 * starter 的 {@code RocketMQListenerConfiguration} 只在容器里还没有同名 bean 定义时才注册它自己的后处理器，
 * 而本配置是用户配置（先于自动配置解析），所以以 starter 的 bean 名注册本类即可让 starter 的版本让位。
 *
 * <p>仅在 RocketMQ 真正启用时生效：类路径上有 starter、配置了 {@code rocketmq.name-server}，
 * 且没有通过 {@code spring.autoconfigure.exclude} 排除 {@code RocketMQAutoConfiguration}（单体模式）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Configuration
@Conditional(ResilientRocketMQConfiguration.OnRocketMQEnabledCondition.class)
@Import(ResilientRocketMQConfiguration.Registrar.class)
public class ResilientRocketMQConfiguration {

    /** starter 注册后处理器时使用的 bean 名（就是它的类全名） */
    static final String STARTER_BPP_BEAN_NAME =
            "org.apache.rocketmq.spring.annotation.RocketMQMessageListenerBeanPostProcessor";

    static final String ROCKETMQ_AUTO_CONFIGURATION =
            "org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration";

    /**
     * 以 starter 的 bean 名注册替代后处理器；starter 的注册器检测到同名 bean 定义后自动跳过
     */
    public static class Registrar implements ImportBeanDefinitionRegistrar {
        @Override
        public void registerBeanDefinitions(AnnotationMetadata metadata, BeanDefinitionRegistry registry) {
            if (!registry.containsBeanDefinition(STARTER_BPP_BEAN_NAME)) {
                registry.registerBeanDefinition(STARTER_BPP_BEAN_NAME,
                        new RootBeanDefinition(ResilientRocketMQMessageListenerBeanPostProcessor.class));
            }
        }
    }

    @Bean
    public ConsumerStartupState rocketMQConsumerStartupState() {
        return new ConsumerStartupState();
    }

    @Bean
    public HealthIndicator rocketMQConsumerHealthIndicator(ConsumerStartupState state) {
        return new RocketMQConsumerHealthIndicator(state);
    }

    @Bean
    public MeterBinder rocketMQConsumerMetrics(ConsumerStartupState state) {
        return registry -> Gauge.builder("lumina.rocketmq.consumer.retrying", state, ConsumerStartupState::retryingCount)
                .description("启动失败、正在后台重试的 RocketMQ 消费者数量")
                .register(registry);
    }

    /**
     * 只在 RocketMQ 自动配置真正生效时启用
     */
    static class OnRocketMQEnabledCondition implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            if (!ClassUtils.isPresent(STARTER_BPP_BEAN_NAME, context.getClassLoader())) {
                return false;
            }
            Environment environment = context.getEnvironment();
            if (!StringUtils.hasText(environment.getProperty("rocketmq.name-server"))) {
                return false;
            }
            List<String> excludes = Binder.get(environment)
                    .bind("spring.autoconfigure.exclude", Bindable.listOf(String.class))
                    .orElse(List.of());
            return excludes.stream().noneMatch(exclude -> exclude != null && exclude.contains(ROCKETMQ_AUTO_CONFIGURATION));
        }
    }
}
