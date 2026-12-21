package io.lumina.framework.mq;

import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.apache.rocketmq.spring.support.RocketMQMessageListenerContainerRegistrar;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * ResilientRocketMQMessageListenerBeanPostProcessor 单元测试
 *
 * <p>固定"broker 不可用不中止启动、后台重试、恢复后进入运行状态"的行为。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ResilientRocketMQMessageListenerBeanPostProcessorTest {

    @RocketMQMessageListener(consumerGroup = "test-group", topic = "TEST_TOPIC")
    static class TestListener implements RocketMQListener<String> {
        @Override
        public void onMessage(String message) {
            // 测试用
        }
    }

    private GenericApplicationContext context;

    private RocketMQMessageListenerContainerRegistrar registrar;

    private ConsumerStartupState state;

    private ResilientRocketMQMessageListenerBeanPostProcessor processor;

    @BeforeEach
    void setUp() throws Exception {
        registrar = mock(RocketMQMessageListenerContainerRegistrar.class);
        state = new ConsumerStartupState();
        context = new GenericApplicationContext();
        context.registerBean(ConsumerStartupState.class, () -> state);
        context.registerBean(RocketMQMessageListenerContainerRegistrar.class, () -> registrar);
        context.refresh();
        processor = new ResilientRocketMQMessageListenerBeanPostProcessor();
        processor.setApplicationContext(context);
        processor.afterPropertiesSet();
    }

    @AfterEach
    void tearDown() {
        processor.destroy();
        context.close();
    }

    @Test
    void aFailingConsumerDoesNotAbortStartup() {
        doThrow(new IllegalStateException("connect to broker failed"))
                .when(registrar).registerContainer(anyString(), any(), any());
        TestListener bean = new TestListener();

        Object result = processor.postProcessAfterInitialization(bean, "testListener");

        // 应用照常启动：监听器 bean 原样返回
        assertThat(result).isSameAs(bean);
        assertThat(state.retryingCount()).isEqualTo(1);
        assertThat(state.retrying().get(0).getConsumerGroup()).isEqualTo("test-group");
        assertThat(state.retrying().get(0).getTopic()).isEqualTo("TEST_TOPIC");
        assertThat(state.retrying().get(0).getLastError()).isEqualTo("connect to broker failed");
    }

    @Test
    void backgroundRetrySucceedsOnceTheBrokerComesBack() {
        doThrow(new IllegalStateException("connect to broker failed"))
                .when(registrar).registerContainer(anyString(), any(), any());
        processor.postProcessAfterInitialization(new TestListener(), "testListener");

        // 第一次后台重试仍然失败：尝试次数累加
        processor.retry("testListener");
        assertThat(state.retryingCount()).isEqualTo(1);
        assertThat(state.retrying().get(0).getAttempts()).isEqualTo(2);

        // broker 恢复
        reset(registrar);
        processor.retry("testListener");

        assertThat(state.retryingCount()).isZero();
        assertThat(state.snapshot().iterator().next().getStatus()).isEqualTo(ConsumerStartupState.Status.STARTED);
        verify(registrar).registerContainer(eq("testListener"), any(), any());

        // 已启动的监听器不再重试
        processor.retry("testListener");
        verifyNoMoreInteractions(registrar);
    }

    @Test
    void aHealthyConsumerStartsOnTheFirstAttemptWithoutRetry() {
        processor.postProcessAfterInitialization(new TestListener(), "testListener");

        assertThat(state.retryingCount()).isZero();
        assertThat(state.snapshot().iterator().next().getStatus()).isEqualTo(ConsumerStartupState.Status.STARTED);
        verify(registrar).registerContainer(eq("testListener"), any(), any());
    }

    @Test
    void beansWithoutTheListenerAnnotationArePassedThrough() {
        Object plain = new Object();

        assertThat(processor.postProcessAfterInitialization(plain, "plain")).isSameAs(plain);
        verify(registrar, never()).registerContainer(anyString(), any(), any());
        assertThat(state.snapshot()).isEmpty();
    }

    @Test
    void retriesBackOffTenSecondsAtATimeUpToSixtySeconds() {
        assertThat(ResilientRocketMQMessageListenerBeanPostProcessor.nextDelay(1)).isEqualTo(10_000L);
        assertThat(ResilientRocketMQMessageListenerBeanPostProcessor.nextDelay(2)).isEqualTo(20_000L);
        assertThat(ResilientRocketMQMessageListenerBeanPostProcessor.nextDelay(5)).isEqualTo(50_000L);
        assertThat(ResilientRocketMQMessageListenerBeanPostProcessor.nextDelay(6)).isEqualTo(60_000L);
        assertThat(ResilientRocketMQMessageListenerBeanPostProcessor.nextDelay(50)).isEqualTo(60_000L);
    }
}
