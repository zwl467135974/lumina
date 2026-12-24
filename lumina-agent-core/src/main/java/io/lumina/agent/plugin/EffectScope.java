package io.lumina.agent.plugin;

import lombok.extern.slf4j.Slf4j;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/**
 * effect 作用域：按登记的逆序撤销一组 {@link Disposable}
 *
 * <p>一个插件的全部注册落在一个作用域里，卸载插件 = 销毁作用域 = 后登记的先撤销。
 * "相关的动作放在同一个 effect 里"才能保证撤销次序符合预期——作用域只保证 effect 之间逆序，
 * 不介入单个 effect 的内部。
 *
 * <p>作用域销毁过程中新登记的 effect 会被立即撤销（不会泄漏），单个 effect 撤销时的异常只记录、
 * 不中断其余 effect 的撤销。
 *
 * <p>作用域带一个<b>来源</b>标签：经它登记的命名空间条目以来源标记是谁登记的。插件的作用域来源就是
 * 插件名；依赖注入回调里开出的子作用域沿用父作用域的来源——插件登记的东西始终算在这个插件名下。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
public final class EffectScope implements Disposable {

    private final String name;

    private final String source;

    private final Deque<Disposable> effects = new ArrayDeque<>();

    private boolean disposed;

    public EffectScope(String name) {
        this(name, name);
    }

    public EffectScope(String name, String source) {
        this.name = name == null || name.isBlank() ? "scope" : name;
        this.source = source == null || source.isBlank() ? this.name : source;
    }

    public String name() {
        return name;
    }

    /**
     * 登记命名空间条目时使用的来源标签
     */
    public String source() {
        return source;
    }

    public boolean isDisposed() {
        synchronized (this) {
            return disposed;
        }
    }

    /**
     * 已登记、尚未撤销的 effect 数
     */
    public int size() {
        synchronized (this) {
            return effects.size();
        }
    }

    /**
     * 登记 effect
     *
     * @return 作用域仍在生效返回 true；作用域已销毁时该 effect 被立即撤销并返回 false
     */
    public boolean add(Disposable effect) {
        Objects.requireNonNull(effect, "effect");
        synchronized (this) {
            if (!disposed) {
                // push 加在队头，poll 从队头取：后登记的先撤销
                effects.push(effect);
                return true;
            }
        }
        disposeQuietly(effect);
        return false;
    }

    @Override
    public void dispose() {
        while (true) {
            Disposable effect;
            synchronized (this) {
                effect = effects.poll();
                if (effect == null) {
                    disposed = true;
                    return;
                }
            }
            // 不持锁调用：撤销回调里可以再登记（会被立即撤销）或再 dispose（幂等）
            disposeQuietly(effect);
        }
    }

    private void disposeQuietly(Disposable effect) {
        try {
            effect.dispose();
        } catch (RuntimeException e) {
            log.warn("撤销 effect 失败（其余 effect 继续撤销）: scope={}, error={}", name, e.getMessage(), e);
        }
    }
}
