package io.lumina.agent.plugin;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/**
 * 插件注册表：作用域、服务、依赖注入与事件总线的内核
 *
 * <p>四件事共用一把锁（结构性变更互斥），派发与读取用快照——处理器 / 回调运行期间增删监听、装卸插件
 * 都不会并发修改正在遍历的集合。回调在锁内同步执行：只做登记，不要阻塞。
 *
 * <ul>
 *   <li><b>作用域</b>：{@link #load} 给插件开一个 {@link EffectScope}，插件经 {@link PluginContext} 登记的
 *       全部 effect 归它；卸载即逆序撤销，{@code apply} 抛异常时同样回滚</li>
 *   <li><b>服务</b>：{@code provide} 按类型发布，{@code service} 取生效中的一个</li>
 *   <li><b>依赖注入</b>：{@code inject} 声明的依赖到齐才激活；生效的提供者被撤回时，依赖它的注入先排空
 *       （撤销激活期间登记的 effect），提供者恢复后重新激活</li>
 *   <li><b>事件总线</b>：五种模式，见各派发方法</li>
 * </ul>
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
public final class PluginRegistry {

    /**
     * 默认优先级（数值小的先执行；同优先级按登记先后）
     */
    public static final int PRIORITY_DEFAULT = 0;

    /**
     * 高优先级：排在普通登记之前（waterfall 的"先拦截"处理器用它）
     */
    public static final int PRIORITY_HIGH = -1000;

    /**
     * 已加载插件的状态
     */
    public record PluginState(String name, boolean loaded, int effects) {
    }

    private static final class ServiceEntry {
        private final Object instance;
        private final EffectScope owner;

        private ServiceEntry(Object instance, EffectScope owner) {
            this.instance = instance;
            this.owner = owner;
        }
    }

    private static final class Injection {
        private final List<String> keys;
        private final Consumer<PluginContext> callback;
        private final String source;
        private final EffectScope owner;
        private EffectScope active;

        private Injection(List<String> keys, Consumer<PluginContext> callback, String source, EffectScope owner) {
            this.keys = keys;
            this.callback = callback;
            this.source = source;
            this.owner = owner;
        }
    }

    private static final class Listener {
        private final String event;
        private final int priority;
        private final long sequence;
        private final boolean once;
        private final Object handler;

        private Listener(String event, int priority, long sequence, boolean once, Object handler) {
            this.event = event;
            this.priority = priority;
            this.sequence = sequence;
            this.once = once;
            this.handler = handler;
        }
    }

    private final Object lock = new Object();

    private final EffectScope rootScope = new EffectScope("root");

    private final PluginContext root = new PluginContext(this, rootScope);

    private final Map<String, List<ServiceEntry>> services = new HashMap<>();

    private final List<Injection> injections = new ArrayList<>();

    private final Map<String, List<Listener>> listeners = new HashMap<>();

    private final Map<String, PluginHandle> plugins = new LinkedHashMap<>();

    private long listenerSequence;

    private final class PluginHandle implements Disposable {
        private final String name;
        private final EffectScope scope;
        private boolean loaded = true;

        private PluginHandle(String name, EffectScope scope) {
            this.name = name;
            this.scope = scope;
        }

        @Override
        public void dispose() {
            synchronized (lock) {
                if (!loaded) {
                    return;
                }
                loaded = false;
                if (plugins.get(name) == this) {
                    plugins.remove(name);
                }
                scope.dispose();
                log.info("插件已卸载: name={}", name);
            }
        }
    }

    /**
     * 宿主使用的根上下文：登记应用生命周期内的服务（随 {@link #disposeAll()} 撤销）
     */
    public PluginContext root() {
        return root;
    }

    /**
     * 加载插件（名字取 {@link Plugin#name()}）
     */
    public Disposable load(Plugin plugin) {
        return load(plugin.name(), plugin);
    }

    /**
     * 加载插件
     *
     * @param name   插件名（注册表内唯一；登记的 effect 以它为来源）
     * @param plugin 插件
     * @return 卸载句柄
     * @throws IllegalStateException 同名插件已加载
     */
    public Disposable load(String name, Plugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("插件名不能为空白");
        }
        synchronized (lock) {
            PluginHandle existing = plugins.get(name);
            if (existing != null && existing.loaded) {
                throw new IllegalStateException("插件已加载: " + name);
            }
            EffectScope scope = new EffectScope(name);
            PluginHandle handle = new PluginHandle(name, scope);
            plugins.put(name, handle);
            try {
                plugin.apply(new PluginContext(this, scope));
            } catch (RuntimeException e) {
                plugins.remove(name);
                // apply 失败：已经登记的 effect 逆序回滚，注册表不留残迹
                scope.dispose();
                throw e;
            }
            log.info("插件已加载: name={}, effects={}", name, liveEffects(scope));
            return handle;
        }
    }

    /**
     * 卸载插件
     *
     * @return 该插件已加载并完成卸载返回 true
     */
    public boolean unload(String name) {
        PluginHandle handle;
        synchronized (lock) {
            handle = plugins.get(name);
        }
        if (handle == null) {
            return false;
        }
        handle.dispose();
        return true;
    }

    /**
     * 已加载插件的状态（按加载先后）
     *
     * <p>effect 数 = 插件自己登记的 + 它的依赖注入处于激活状态时登记的：插件经 {@code inject} 登记的东西
     * 也算在它名下，否则"登记了 7 个提供者"的插件会显示成 1。
     */
    public List<PluginState> states() {
        synchronized (lock) {
            List<PluginState> result = new ArrayList<>();
            plugins.forEach((name, handle) ->
                    result.add(new PluginState(name, handle.loaded, liveEffects(handle.scope))));
            return result;
        }
    }

    /**
     * 作用域里仍在生效的 effect 数（含激活中的依赖注入子作用域，递归）
     */
    private int liveEffects(EffectScope scope) {
        int count = scope.size();
        for (Injection injection : injections) {
            if (injection.owner == scope && injection.active != null) {
                count += liveEffects(injection.active);
            }
        }
        return count;
    }

    /**
     * 卸载全部插件（后加载的先卸载）并撤销根作用域上的服务
     */
    public void disposeAll() {
        List<PluginHandle> handles;
        synchronized (lock) {
            handles = new ArrayList<>(plugins.values());
        }
        for (int i = handles.size() - 1; i >= 0; i--) {
            handles.get(i).dispose();
        }
        rootScope.dispose();
    }

    // ---------- 服务与依赖注入 ----------

    <T> Disposable provide(EffectScope scope, Class<T> type, T instance) {
        Objects.requireNonNull(instance, "instance");
        String key = type.getName();
        ServiceEntry entry = new ServiceEntry(instance, scope);
        synchronized (lock) {
            services.computeIfAbsent(key, k -> new ArrayList<>()).add(entry);
            Disposable handle = () -> withdraw(key, entry);
            if (scope.add(handle)) {
                satisfy(key);
            }
            return handle;
        }
    }

    /**
     * 生效中的服务；没有提供者返回 null
     */
    public <T> T service(Class<T> type) {
        String key = type.getName();
        synchronized (lock) {
            List<ServiceEntry> stack = services.get(key);
            if (stack == null || stack.isEmpty()) {
                return null;
            }
            @SuppressWarnings("unchecked")
            T instance = (T) stack.get(stack.size() - 1).instance;
            return instance;
        }
    }

    /**
     * 有提供者的服务类型名
     */
    public List<String> serviceKeys() {
        synchronized (lock) {
            Set<String> keys = new TreeSet<>();
            services.forEach((key, stack) -> {
                if (!stack.isEmpty()) {
                    keys.add(key);
                }
            });
            return new ArrayList<>(keys);
        }
    }

    Disposable inject(EffectScope scope, List<Class<?>> types, Consumer<PluginContext> callback) {
        Objects.requireNonNull(callback, "callback");
        List<String> keys = types.stream().map(Class::getName).toList();
        Injection injection = new Injection(keys, callback, scope.source(), scope);
        synchronized (lock) {
            injections.add(injection);
            Disposable handle = () -> cancel(injection);
            if (scope.add(handle) && allAvailable(injection)) {
                activate(injection);
            }
            return handle;
        }
    }

    private void withdraw(String key, ServiceEntry entry) {
        synchronized (lock) {
            List<ServiceEntry> stack = services.get(key);
            int index = stack == null ? -1 : stack.indexOf(entry);
            if (index < 0) {
                return;
            }
            boolean wasEffective = index == stack.size() - 1;
            stack.remove(index);
            if (stack.isEmpty()) {
                services.remove(key);
            }
            if (!wasEffective) {
                // 撤回的是被后来者盖住的那个提供者，依赖方看到的服务没变
                return;
            }
            // 依赖方先排空，提供者再撤回
            for (Injection injection : new ArrayList<>(injections)) {
                if (injection.active != null && injection.keys.contains(key)) {
                    deactivate(injection);
                }
            }
            if (!stack.isEmpty()) {
                // 还有提供者：依赖方按新的提供者重新激活
                satisfy(key);
            }
        }
    }

    private void satisfy(String key) {
        for (Injection injection : new ArrayList<>(injections)) {
            if (injection.active == null && injection.keys.contains(key) && allAvailable(injection)) {
                activate(injection);
            }
        }
    }

    private boolean allAvailable(Injection injection) {
        for (String key : injection.keys) {
            List<ServiceEntry> stack = services.get(key);
            if (stack == null || stack.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private void activate(Injection injection) {
        // 子作用域沿用声明依赖的那个作用域的来源：激活回调里登记的条目仍算在原插件名下
        EffectScope scope = new EffectScope("inject", injection.source);
        injection.active = scope;
        try {
            injection.callback.accept(new PluginContext(this, scope));
        } catch (RuntimeException e) {
            // 回调失败：撤销这次激活登记的 effect，等下次有提供者时再试
            log.warn("插件依赖激活回调失败（已回滚本次激活的 effect）: keys={}, error={}",
                    injection.keys, e.getMessage(), e);
            deactivate(injection);
        }
    }

    private void deactivate(Injection injection) {
        EffectScope scope = injection.active;
        if (scope != null) {
            injection.active = null;
            scope.dispose();
        }
    }

    private void cancel(Injection injection) {
        synchronized (lock) {
            deactivate(injection);
            injections.remove(injection);
        }
    }

    // ---------- 事件总线 ----------

    Disposable subscribe(EffectScope scope, String event, int priority, boolean once, Object handler) {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(handler, "handler");
        synchronized (lock) {
            Listener listener = new Listener(event, priority, listenerSequence++, once, handler);
            List<Listener> list = listeners.computeIfAbsent(event, k -> new ArrayList<>());
            // 插到第一个优先级更大的监听之前：优先级升序，同优先级保持登记先后
            int position = 0;
            while (position < list.size() && list.get(position).priority <= priority) {
                position++;
            }
            list.add(position, listener);
            Disposable handle = () -> removeListener(listener);
            scope.add(handle);
            return handle;
        }
    }

    private void removeListener(Listener listener) {
        synchronized (lock) {
            List<Listener> list = listeners.get(listener.event);
            if (list == null) {
                return;
            }
            list.remove(listener);
            if (list.isEmpty()) {
                listeners.remove(listener.event);
            }
        }
    }

    private List<Listener> snapshot(String event) {
        synchronized (lock) {
            List<Listener> list = listeners.get(event);
            return list == null || list.isEmpty() ? List.of() : new ArrayList<>(list);
        }
    }

    /**
     * 是否有处理器监听该事件
     */
    public boolean hasListeners(String event) {
        synchronized (lock) {
            List<Listener> list = listeners.get(event);
            return list != null && !list.isEmpty();
        }
    }

    /**
     * 有处理器监听的事件名
     */
    public List<String> events() {
        synchronized (lock) {
            return new ArrayList<>(new TreeSet<>(listeners.keySet()));
        }
    }

    <T> Disposable register(EffectScope scope, Namespace<T> namespace, String key, T value) {
        Disposable handle = namespace.register(key, value, scope.source());
        scope.add(handle);
        return handle;
    }

    /**
     * emit：按登记顺序调用全部处理器，不关心返回值
     *
     * <p>只用于旁观：处理器抛出的异常被隔离（记录后继续调用其余处理器），事件的发布方不受影响。
     */
    @SuppressWarnings("unchecked")
    public <T> void emit(String event, T payload) {
        for (Listener listener : snapshot(event)) {
            if (listener.once) {
                removeListener(listener);
            }
            try {
                ((Consumer<T>) listener.handler).accept(payload);
            } catch (RuntimeException e) {
                log.warn("事件处理器异常（已隔离，其余处理器继续）: event={}, handler={}",
                        event, listener.handler.getClass().getName(), e);
            }
        }
    }

    /**
     * waterfall：值依次流过全部处理器，返回最终的值
     *
     * <p>处理器是围绕式中间件（{@link WaterfallHandler}）：不调用 next 即短路，后面的处理器不再执行。
     */
    @SuppressWarnings("unchecked")
    public <T> T waterfall(String event, T input) {
        return runWaterfall(event, snapshot(event), 0, input);
    }

    @SuppressWarnings("unchecked")
    private <T> T runWaterfall(String event, List<Listener> listeners, int index, T input) {
        if (index >= listeners.size()) {
            return input;
        }
        WaterfallHandler<T> handler = (WaterfallHandler<T>) listeners.get(index).handler;
        try {
            return handler.handle(input, next -> runWaterfall(event, listeners, index + 1, next));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new PluginException("waterfall 处理器异常: event=" + event, e);
        }
    }

    /**
     * bail：按登记顺序调用，第一个返回非 null 结果的处理器生效，后面的不再执行
     *
     * <p>同步模式——"一票否决 / 第一个能处理的接手"的形态。
     */
    @SuppressWarnings("unchecked")
    public <T, R> R bail(String event, T payload) {
        for (Listener listener : snapshot(event)) {
            Object result = invoke(event, listener, payload);
            if (result != null) {
                if (result instanceof Mono || result instanceof CompletionStage) {
                    throw new PluginException("bail 是同步模式，处理器不能返回异步结果（需要等待请用 serial）: event="
                            + event, null);
                }
                return (R) result;
            }
        }
        return null;
    }

    /**
     * serial：按登记顺序逐个调用并等待结果，第一个非 null 结果生效（短路），其余处理器不再执行
     *
     * <p>处理器可以直接返回值，也可以返回 {@code Mono} / {@code CompletionStage}；
     * 订阅时才开始调用。
     */
    @SuppressWarnings("unchecked")
    public <T, R> Mono<R> serial(String event, T payload) {
        return Flux.defer(() -> Flux.fromIterable(snapshot(event)))
                .concatMap(listener -> adapt(invoke(event, listener, payload)))
                .filter(Objects::nonNull)
                .next()
                .map(result -> (R) result);
    }

    /**
     * parallel：调用全部处理器并等待结果，返回全部非 null 结果
     *
     * <p>处理器可以直接返回值，也可以返回 {@code Mono} / {@code CompletionStage}；
     * 订阅时才开始调用。任一处理器失败即整体失败。
     */
    @SuppressWarnings("unchecked")
    public <T, R> Mono<List<R>> parallel(String event, T payload) {
        return Flux.defer(() -> Flux.fromIterable(snapshot(event)))
                .flatMap(listener -> adapt(invoke(event, listener, payload)))
                .filter(Objects::nonNull)
                .collectList()
                .map(list -> (List<R>) list);
    }

    @SuppressWarnings("unchecked")
    private <T> Object invoke(String event, Listener listener, T payload) {
        try {
            return ((ResultHandler<T>) listener.handler).handle(payload);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new PluginException("事件处理器异常: event=" + event, e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Mono<Object> adapt(Object result) {
        if (result == null) {
            return Mono.empty();
        }
        if (result instanceof Mono<?> mono) {
            return (Mono<Object>) mono;
        }
        if (result instanceof CompletionStage<?> stage) {
            return (Mono<Object>) Mono.fromCompletionStage(stage);
        }
        return Mono.just(result);
    }
}
