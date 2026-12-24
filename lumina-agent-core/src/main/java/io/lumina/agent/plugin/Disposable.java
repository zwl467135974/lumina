package io.lumina.agent.plugin;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 可逆 effect 的句柄
 *
 * <p>插件在 {@link PluginContext} 上的每一次注册（服务、命名空间条目、事件监听、依赖注入）都返回一个
 * {@code Disposable}，调用 {@link #dispose()} 撤销这一次注册。约定幂等：重复调用没有副作用。
 *
 * <p>经 {@link PluginContext} 取得的句柄不必手动 dispose——插件卸载时由所属的 {@link EffectScope}
 * 按登记的逆序统一撤销；只在需要"提前撤销这一个 effect"时才手动调用。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@FunctionalInterface
public interface Disposable {

    /**
     * 撤销注册（幂等）
     */
    void dispose();

    /**
     * 把一段清理动作包成幂等的 Disposable
     */
    static Disposable of(Runnable action) {
        AtomicBoolean disposed = new AtomicBoolean();
        return () -> {
            if (disposed.compareAndSet(false, true)) {
                action.run();
            }
        };
    }

    /**
     * 什么都不做的 Disposable
     */
    static Disposable noop() {
        return () -> {
        };
    }
}
