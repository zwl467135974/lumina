package io.lumina.agent.engine;

import io.agentscope.core.message.Msg;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Provider Failover 执行器
 *
 * <p>按优先级依次尝试 Provider 链，可重试异常（超时/5xx/429）触发 failover，
 * 不可重试异常（鉴权/参数错误）直接抛出。
 *
 * @author Lumina Team
 * @since 3.3.1
 */
@Slf4j
public final class ProviderFailover {

    private ProviderFailover() {}

    /**
     * 按 Provider 链执行，失败时自动切换到下一个
     *
     * @param providers Provider 执行链（按优先级排序）
     * @param names     Provider 名称（用于日志）
     * @return 第一个成功的执行结果
     * @throws RuntimeException 全部失败时抛出最后一个异常
     */
    public static Msg executeWithFailover(List<Supplier<Msg>> providers, List<String> names) {
        if (providers == null || providers.isEmpty()) {
            throw new IllegalArgumentException("Provider 链不能为空");
        }

        Exception lastException = null;
        for (int i = 0; i < providers.size(); i++) {
            String name = (names != null && i < names.size()) ? names.get(i) : "provider-" + i;
            try {
                Msg result = providers.get(i).get();
                if (result != null) {
                    if (i > 0) {
                        log.info("Failover 成功: 已切换到 {} (第 {}/{} 个 Provider)", name, i + 1, providers.size());
                    }
                    return result;
                }
                log.warn("Provider {} 返回空响应，尝试下一个", name);
                lastException = new IllegalStateException("Provider " + name + " 返回空响应");
            } catch (Exception e) {
                lastException = e;
                if (isFailoverEligible(e)) {
                    log.warn("Provider {} 失败（{}），切换到下一个 Provider", name, e.getMessage());
                } else {
                    // 不可重试异常（鉴权/参数错误），直接抛出
                    log.error("Provider {} 失败（不可重试），终止 failover: {}", name, e.getMessage());
                    throw e;
                }
            }
        }

        // 全部失败
        throw new RuntimeException("所有 Provider 均失败，最后错误: "
                + (lastException != null ? lastException.getMessage() : "unknown"), lastException);
    }

    /**
     * 流式版的 Provider 链：某个 Provider 的流在一个分片都还没发出去时因可切换的错误失败（或什么都没发就结束），
     * 就换下一个 Provider 从头开始。
     *
     * <p>已经发过分片（正文 / 思考 / 工具调用已经到过客户端）就不再切换——半截回答接上另一家模型重新作的回答读不出来，
     * 按原错误结束。不可切换的错误（鉴权 / 参数错误）与同步版一致，直接抛出。
     *
     * @param providers Provider 执行链（按优先级排序）；每次订阅各自取一遍，"发过分片"的状态不跨订阅
     * @param names     Provider 名称（用于日志）
     */
    public static <T> Flux<T> streamWithFailover(List<Supplier<Flux<T>>> providers, List<String> names) {
        if (providers == null || providers.isEmpty()) {
            throw new IllegalArgumentException("Provider 链不能为空");
        }
        Flux<T> downstream = null;
        for (int i = providers.size() - 1; i >= 0; i--) {
            final int index = i;
            final Supplier<Flux<T>> attempt = providers.get(i);
            final Flux<T> next = downstream;
            downstream = Flux.defer(() -> {
                AtomicBoolean emitted = new AtomicBoolean();
                Flux<T> source;
                try {
                    source = attempt.get();
                } catch (Exception e) {
                    source = Flux.error(e);
                }
                Flux<T> attemptStream = source.doOnNext(chunk -> emitted.set(true));
                if (next == null) {
                    return attemptStream;
                }
                return attemptStream
                        .onErrorResume(e -> {
                            if (emitted.get() || !isFailoverEligible(e)) {
                                return Flux.error(e);
                            }
                            log.warn("Provider {} 失败（{}），切换到下一个 Provider", name(names, index), e.getMessage());
                            return next;
                        })
                        .switchIfEmpty(Flux.defer(() -> {
                            log.warn("Provider {} 没有返回任何内容，切换到下一个 Provider", name(names, index));
                            return next;
                        }));
            });
        }
        return downstream;
    }

    private static String name(List<String> names, int index) {
        return names != null && index < names.size() ? names.get(index) : "provider-" + index;
    }

    /**
     * 判断异常是否可触发 failover（网络/限流类异常）
     */
    static boolean isFailoverEligible(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof java.io.IOException
                    || current instanceof java.util.concurrent.TimeoutException) {
                return true;
            }
            String msg = current.getMessage();
            if (msg != null && (msg.contains("timeout")
                    || msg.contains("connection refused")
                    || msg.contains("Connection refused")
                    || msg.contains("502")
                    || msg.contains("503")
                    || msg.contains("504")
                    || msg.contains("Too Many Requests")
                    || msg.contains("429")
                    || msg.contains("Service Unavailable"))) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
