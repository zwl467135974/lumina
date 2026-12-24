package io.lumina.agent.plugin;

/**
 * 产生结果的事件处理器（bail / serial / parallel 三种模式共用）
 *
 * <p>返回 {@code null} 表示"不产生结果"。{@link PluginRegistry#bail} 是同步模式，只认直接返回的值；
 * {@link PluginRegistry#serial} / {@link PluginRegistry#parallel} 会等待返回的 {@code Mono} /
 * {@code CompletionStage}。
 *
 * <p>异常向上传播（决策链不能悄悄少一环）；只有 {@link PluginRegistry#emit} 的处理器异常被隔离。
 *
 * @param <T> 事件载荷类型
 * @author Lumina Team
 * @since 3.15.0
 */
@FunctionalInterface
public interface ResultHandler<T> {

    Object handle(T input) throws Exception;
}
