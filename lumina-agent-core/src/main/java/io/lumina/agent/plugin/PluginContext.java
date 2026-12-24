package io.lumina.agent.plugin;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 插件的注册上下文：插件登记 effect 的唯一入口
 *
 * <p>一个上下文绑定一个 {@link EffectScope}（插件的、依赖注入回调的或宿主的根作用域），经它登记的
 * 每一次注册都返回 {@link Disposable} 并自动归属该作用域——卸载时逆序撤销，不必逐个手动 dispose。
 * 上下文不是线程 confined 的：登记方法可以并发调用。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public final class PluginContext {

    private final PluginRegistry registry;

    private final EffectScope scope;

    PluginContext(PluginRegistry registry, EffectScope scope) {
        this.registry = registry;
        this.scope = scope;
    }

    /**
     * 所属作用域的名字（登记命名空间条目时作为来源）
     */
    public String scope() {
        return scope.name();
    }

    // ---------- 服务与依赖注入 ----------

    /**
     * 发布服务（同类型可以有多个提供者，最后发布的生效；撤回后露出前一个）
     */
    public <T> Disposable provide(Class<T> type, T instance) {
        return registry.provide(scope, type, instance);
    }

    /**
     * 取生效中的服务；没有提供者返回 null
     */
    public <T> T service(Class<T> type) {
        return registry.service(type);
    }

    /**
     * 声明对一个服务的依赖：服务可用时回调被激活；提供者全部撤回时，回调里登记的 effect 先被撤销，
     * 服务恢复后重新激活
     *
     * <p>声明时服务已可用则立即激活（在本次调用内同步执行回调）。
     *
     * @return 取消依赖的句柄（撤销当前激活的效果，之后不再激活）
     */
    public <T> Disposable inject(Class<T> type, BiConsumer<PluginContext, T> callback) {
        return registry.inject(scope, List.of(type), context -> callback.accept(context, context.service(type)));
    }

    /**
     * 声明对一组服务的依赖：全部可用时才激活（语义同 {@link #inject(Class, BiConsumer)}）
     *
     * <p>回调里用传入的上下文取服务、登记 effect。
     */
    public Disposable inject(List<Class<?>> types, Consumer<PluginContext> callback) {
        return registry.inject(scope, types, callback);
    }

    // ---------- 命名空间 ----------

    /**
     * 向命名空间登记条目（来源记为本作用域）
     */
    public <T> Disposable register(Namespace<T> namespace, String key, T value) {
        return registry.register(scope, namespace, key, value);
    }

    // ---------- 事件总线 ----------

    /**
     * 监听事件（emit 模式）：按登记顺序被调用，异常被隔离
     */
    public <T> Disposable on(String event, Consumer<? super T> handler) {
        return on(event, PluginRegistry.PRIORITY_DEFAULT, handler);
    }

    /**
     * 监听事件并指定优先级（数值小的先执行）
     */
    public <T> Disposable on(String event, int priority, Consumer<? super T> handler) {
        return registry.subscribe(scope, event, priority, false, handler);
    }

    /**
     * 只响应一次的事件监听
     */
    public <T> Disposable once(String event, Consumer<? super T> handler) {
        return registry.subscribe(scope, event, PluginRegistry.PRIORITY_DEFAULT, true, handler);
    }

    /**
     * 监听 waterfall 模式的事件（围绕式中间件，见 {@link WaterfallHandler}）
     */
    public <T> Disposable onWaterfall(String event, WaterfallHandler<T> handler) {
        return onWaterfall(event, PluginRegistry.PRIORITY_DEFAULT, handler);
    }

    /**
     * 监听 waterfall 模式的事件并指定优先级（高优先级的处理器先拿到值，可以先行短路）
     */
    public <T> Disposable onWaterfall(String event, int priority, WaterfallHandler<T> handler) {
        return registry.subscribe(scope, event, priority, false, handler);
    }

    /**
     * 监听 bail / serial 模式的事件：返回非 null 结果即生效（短路）
     */
    public <T> Disposable onBail(String event, ResultHandler<T> handler) {
        return registry.subscribe(scope, event, PluginRegistry.PRIORITY_DEFAULT, false, handler);
    }

    /**
     * 监听 parallel 模式的事件：全部处理器的非 null 结果都会被收集
     */
    public <T> Disposable onParallel(String event, ResultHandler<T> handler) {
        return registry.subscribe(scope, event, PluginRegistry.PRIORITY_DEFAULT, false, handler);
    }
}
