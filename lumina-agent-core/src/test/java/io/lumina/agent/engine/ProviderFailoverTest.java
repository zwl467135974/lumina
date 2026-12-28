package io.lumina.agent.engine;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ProviderFailover 单元测试
 *
 * <p>验证 failover 链的核心逻辑：成功直通、可重试异常切换、不可重试异常终止。
 *
 * @author Lumina Team
 * @since 3.3.1
 */
class ProviderFailoverTest {

    private Msg dummyMsg() {
        return Msg.builder().role(MsgRole.ASSISTANT).textContent("ok").build();
    }

    @Test
    void firstProviderSucceedsNoFailover() {
        Msg result = ProviderFailover.executeWithFailover(
                List.of(() -> dummyMsg()),
                List.of("primary"));

        assertThat(result.getTextContent()).isEqualTo("ok");
    }

    @Test
    void timeoutTriggersFailover() {
        Msg result = ProviderFailover.executeWithFailover(
                List.of(
                        () -> { throw new RuntimeException("connection timeout"); },
                        () -> dummyMsg()
                ),
                List.of("primary", "fallback"));

        assertThat(result.getTextContent()).isEqualTo("ok");
    }

    @Test
    void rateLimitTriggersFailover() {
        Msg result = ProviderFailover.executeWithFailover(
                List.of(
                        () -> { throw new RuntimeException("429 Too Many Requests"); },
                        () -> dummyMsg()
                ),
                List.of("primary", "fallback"));

        assertThat(result.getTextContent()).isEqualTo("ok");
    }

    @Test
    void authErrorDoesNotTriggerFailover() {
        // 鉴权错误不可重试，应直接抛出
        assertThatThrownBy(() -> ProviderFailover.executeWithFailover(
                List.of(
                        () -> { throw new RuntimeException("401 Unauthorized: invalid api key"); },
                        () -> dummyMsg()
                ),
                List.of("primary", "fallback")))
                .hasMessageContaining("401");
    }

    @Test
    void allProvidersFailThrowsLastException() {
        assertThatThrownBy(() -> ProviderFailover.executeWithFailover(
                List.of(
                        () -> { throw new RuntimeException("503 timeout"); },
                        () -> { throw new RuntimeException("connection refused"); }
                ),
                List.of("primary", "fallback")))
                .hasMessageContaining("所有 Provider 均失败");
    }

    @Test
    void emptyChainThrowsIllegalArgument() {
        assertThatThrownBy(() -> ProviderFailover.executeWithFailover(List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nullResponseTriggersFailover() {
        Msg result = ProviderFailover.executeWithFailover(
                List.of(
                        () -> null,
                        () -> dummyMsg()
                ),
                List.of("primary", "fallback"));

        assertThat(result.getTextContent()).isEqualTo("ok");
    }

    @Test
    void isFailoverEligibleDetectsNetworkErrors() {
        assertThat(ProviderFailover.isFailoverEligible(new java.io.IOException("broken pipe"))).isTrue();
        assertThat(ProviderFailover.isFailoverEligible(new java.util.concurrent.TimeoutException())).isTrue();
        assertThat(ProviderFailover.isFailoverEligible(new RuntimeException("502 Bad Gateway"))).isTrue();
    }

    @Test
    void isFailoverEligibleRejectsBusinessErrors() {
        assertThat(ProviderFailover.isFailoverEligible(new RuntimeException("invalid parameter"))).isFalse();
        assertThat(ProviderFailover.isFailoverEligible(new RuntimeException("401 Unauthorized"))).isFalse();
    }

    // ==================== 流式版 ====================

    private static final List<String> TWO = List.of("primary", "fallback");

    @Test
    void aStreamThatFailsBeforeEmittingAnythingMovesToTheNextProvider() {
        List<String> asked = new java.util.ArrayList<>();
        reactor.core.publisher.Flux<String> stream = ProviderFailover.streamWithFailover(List.of(
                () -> { asked.add("primary"); return reactor.core.publisher.Flux.error(new java.io.IOException("Connection refused")); },
                () -> { asked.add("fallback"); return reactor.core.publisher.Flux.just("from-fallback"); }),
                TWO);

        assertThat(stream.collectList().block()).containsExactly("from-fallback");
        assertThat(asked).containsExactly("primary", "fallback");
    }

    @Test
    void aHealthyFirstProviderMeansTheRestAreNeverAsked() {
        java.util.concurrent.atomic.AtomicInteger fallbackCalls = new java.util.concurrent.atomic.AtomicInteger();
        reactor.core.publisher.Flux<String> stream = ProviderFailover.streamWithFailover(List.of(
                () -> reactor.core.publisher.Flux.just("from-primary"),
                () -> { fallbackCalls.incrementAndGet(); return reactor.core.publisher.Flux.just("from-fallback"); }),
                TWO);

        assertThat(stream.collectList().block()).containsExactly("from-primary");
        assertThat(fallbackCalls).hasValue(0);
    }

    @Test
    void aStreamThatFailsAfterItAlreadyAnsweredIsNotSwitched() {
        // 半截回答之后出错：换一家模型从头作答，接到半截回答后面读不出来——按原错误结束
        java.util.concurrent.atomic.AtomicInteger fallbackCalls = new java.util.concurrent.atomic.AtomicInteger();
        reactor.core.publisher.Flux<String> stream = ProviderFailover.streamWithFailover(List.of(
                () -> reactor.core.publisher.Flux.concat(reactor.core.publisher.Flux.just("partial"),
                        reactor.core.publisher.Flux.error(new java.io.IOException("Connection refused"))),
                () -> { fallbackCalls.incrementAndGet(); return reactor.core.publisher.Flux.just("from-fallback"); }),
                TWO);

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("Connection refused");
        assertThat(fallbackCalls).hasValue(0);
    }

    @Test
    void anIneligibleErrorEndsTheStreamWithoutSwitching() {
        // 鉴权 / 参数错误：换 Provider 也没用，与同步版一致直接抛出
        java.util.concurrent.atomic.AtomicInteger fallbackCalls = new java.util.concurrent.atomic.AtomicInteger();
        reactor.core.publisher.Flux<String> stream = ProviderFailover.streamWithFailover(List.of(
                () -> reactor.core.publisher.Flux.error(new RuntimeException("401 Unauthorized")),
                () -> { fallbackCalls.incrementAndGet(); return reactor.core.publisher.Flux.just("from-fallback"); }),
                TWO);

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("401");
        assertThat(fallbackCalls).hasValue(0);
    }

    @Test
    void aProviderThatThrowsWhileBuildingItsStreamCountsAsAFailure() {
        List<String> asked = new java.util.ArrayList<>();
        reactor.core.publisher.Flux<String> stream = ProviderFailover.streamWithFailover(List.of(
                () -> { asked.add("primary"); throw new IllegalStateException("503 Service Unavailable"); },
                () -> { asked.add("fallback"); return reactor.core.publisher.Flux.just("from-fallback"); }),
                TWO);

        assertThat(stream.collectList().block()).containsExactly("from-fallback");
        assertThat(asked).containsExactly("primary", "fallback");
    }

    @Test
    void aProviderThatCompletesWithoutEmittingAnythingMovesToTheNextProvider() {
        reactor.core.publisher.Flux<String> stream = ProviderFailover.streamWithFailover(List.of(
                () -> reactor.core.publisher.Flux.empty(),
                () -> reactor.core.publisher.Flux.just("from-fallback")),
                TWO);

        assertThat(stream.collectList().block()).containsExactly("from-fallback");
    }

    @Test
    void whenEveryProviderFailsTheLastErrorIsTheOneRaised() {
        reactor.core.publisher.Flux<String> stream = ProviderFailover.streamWithFailover(List.of(
                () -> reactor.core.publisher.Flux.error(new java.io.IOException("502 Bad Gateway")),
                () -> reactor.core.publisher.Flux.error(new java.io.IOException("504 Gateway Timeout"))),
                TWO);

        assertThatThrownBy(() -> stream.collectList().block()).hasMessageContaining("504");
    }

    @Test
    void theLastProviderIsEmptyTheStreamJustCompletes() {
        reactor.core.publisher.Flux<String> stream = ProviderFailover.streamWithFailover(List.of(
                () -> reactor.core.publisher.Flux.empty()),
                List.of("only"));

        assertThat(stream.collectList().block()).isEmpty();
    }

    @Test
    void emittingStateIsPerSubscription() {
        // 第二次订阅时主 Provider 已恢复：不能因为上一次"发过分片"就跳过它
        java.util.concurrent.atomic.AtomicBoolean primaryHealthy = new java.util.concurrent.atomic.AtomicBoolean(false);
        reactor.core.publisher.Flux<String> stream = ProviderFailover.streamWithFailover(List.of(
                () -> primaryHealthy.get() ? reactor.core.publisher.Flux.just("from-primary")
                        : reactor.core.publisher.Flux.error(new java.io.IOException("Connection refused")),
                () -> reactor.core.publisher.Flux.just("from-fallback")),
                TWO);

        assertThat(stream.collectList().block()).containsExactly("from-fallback");
        primaryHealthy.set(true);
        assertThat(stream.collectList().block()).containsExactly("from-primary");
    }

    @Test
    void anEmptyStreamChainThrowsIllegalArgument() {
        assertThatThrownBy(() -> ProviderFailover.streamWithFailover(List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
