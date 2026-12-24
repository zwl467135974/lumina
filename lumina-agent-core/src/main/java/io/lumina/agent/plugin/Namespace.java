package io.lumina.agent.plugin;

import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 命名空间：一类扩展点的注册表（工具、Agent 类型、模型提供者各一个）
 *
 * <p>每个条目带 <b>来源</b>（哪个插件 / 模块登记的），登记返回 {@link Disposable}——同一个键可以先后登记多次，
 * 生效的是最后一次，撤销其中某一次后露出它之前的那一次；全部撤销后条目消失。条目的"生效值"发生变化
 * （新增 / 被覆盖 / 撤销后露出前一个 / 移除）时通知监听者；接入 {@link PluginRegistry} 之后，
 * 变化同时作为事件 {@code namespace.<名称>.changed} 发到事件总线上。
 *
 * <p>键的大小写策略由构造参数决定：工具名区分大小写，Agent 类型 / 模型类型不区分。
 *
 * @param <T> 条目类型
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
public class Namespace<T> {

    /**
     * 变化类型
     */
    public enum ChangeType {
        /** 新增条目 */
        ADDED,
        /** 生效值被新登记覆盖，或撤销后露出了前一次登记 */
        UPDATED,
        /** 条目移除（没有前一次登记可以露出） */
        REMOVED
    }

    /**
     * 生效中的条目
     */
    public record Entry<T>(String key, T value, String source) {
    }

    /**
     * 生效值的变化
     *
     * @param previous 变化前的生效值（新增时为 null）
     */
    public record Change<T>(ChangeType type, String key, T value, T previous, String source) {
    }

    /**
     * 单次登记（同一键上的登记按先后叠成一摞，末尾的生效）
     */
    private static final class Registration {
        private final String key;
        private final Object value;
        private final String source;
        private boolean active = true;

        private Registration(String key, Object value, String source) {
            this.key = key;
            this.value = value;
            this.source = source;
        }
    }

    private final String name;

    private final Class<T> type;

    private final Function<String, String> keyNormalizer;

    private final Map<String, List<Registration>> stacks = new HashMap<>();

    private final List<Consumer<Change<T>>> listeners = new ArrayList<>();

    private volatile PluginRegistry registry;

    public Namespace(String name, Class<T> type) {
        this(name, type, null);
    }

    public Namespace(String name, Class<T> type, Function<String, String> keyNormalizer) {
        this.name = Objects.requireNonNull(name, "name");
        this.type = Objects.requireNonNull(type, "type");
        this.keyNormalizer = keyNormalizer != null ? keyNormalizer : String::trim;
    }

    /**
     * 不区分大小写的键归一化
     */
    public static String lowercase(String key) {
        return key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 命名空间变化在事件总线上的事件名
     */
    public static String changedEvent(String namespaceName) {
        return "namespace." + namespaceName + ".changed";
    }

    public String name() {
        return name;
    }

    public Class<T> type() {
        return type;
    }

    /**
     * 登记条目
     *
     * @param key    条目键
     * @param value  条目值
     * @param source 来源（插件名 / 模块名），只用于查看与排障
     * @return 撤销这次登记的句柄
     */
    public Disposable register(String key, T value, String source) {
        String normalized = normalize(key);
        Objects.requireNonNull(value, "value");
        Registration reg = new Registration(normalized, value, source);
        Change<T> change;
        synchronized (this) {
            List<Registration> stack = stacks.computeIfAbsent(normalized, k -> new ArrayList<>());
            T previous = stack.isEmpty() ? null : topOf(stack);
            stack.add(reg);
            change = new Change<>(previous == null ? ChangeType.ADDED : ChangeType.UPDATED,
                    normalized, value, previous, reg.source);
        }
        notify(change);
        return () -> remove(reg);
    }

    /**
     * 移除键上的全部登记
     *
     * @return 键上有登记返回 true
     */
    @SuppressWarnings("unchecked")
    public boolean remove(String key) {
        String normalized = normalize(key);
        Change<T> change;
        synchronized (this) {
            List<Registration> stack = stacks.get(normalized);
            if (stack == null || stack.isEmpty()) {
                return false;
            }
            Registration effective = stack.get(stack.size() - 1);
            stack.forEach(r -> r.active = false);
            stack.clear();
            stacks.remove(normalized);
            change = new Change<>(ChangeType.REMOVED, normalized, null, (T) effective.value, effective.source);
        }
        notify(change);
        return true;
    }

    @SuppressWarnings("unchecked")
    private void remove(Registration reg) {
        Change<T> change;
        synchronized (this) {
            if (!reg.active) {
                return;
            }
            List<Registration> stack = stacks.get(reg.key);
            int index = stack == null ? -1 : stack.indexOf(reg);
            reg.active = false;
            if (index < 0) {
                return;
            }
            boolean wasEffective = index == stack.size() - 1;
            stack.remove(index);
            if (stack.isEmpty()) {
                stacks.remove(reg.key);
            }
            if (!wasEffective) {
                // 撤销的是被后来者覆盖的那一次，生效值没变
                return;
            }
            if (stack.isEmpty()) {
                change = new Change<>(ChangeType.REMOVED, reg.key, null, (T) reg.value, reg.source);
            } else {
                // 撤销的是生效的那一次：露出前一次登记
                Registration next = stack.get(stack.size() - 1);
                change = new Change<>(ChangeType.UPDATED, reg.key, (T) next.value, (T) reg.value, next.source);
            }
        }
        notify(change);
    }

    /**
     * 一摞登记里生效的那一次的值
     */
    @SuppressWarnings("unchecked")
    private T topOf(List<Registration> stack) {
        return (T) stack.get(stack.size() - 1).value;
    }

    /**
     * 生效中的条目值；没有登记返回 null
     */
    @SuppressWarnings("unchecked")
    public T get(String key) {
        String normalized = normalize(key);
        synchronized (this) {
            List<Registration> stack = stacks.get(normalized);
            return stack == null || stack.isEmpty() ? null : (T) stack.get(stack.size() - 1).value;
        }
    }

    /**
     * 生效中的键（按键名排序）
     */
    public List<String> keys() {
        TreeSet<String> keys = new TreeSet<>();
        synchronized (this) {
            stacks.forEach((k, stack) -> {
                if (!stack.isEmpty()) {
                    keys.add(k);
                }
            });
        }
        return new ArrayList<>(keys);
    }

    /**
     * 生效中的条目（按键名排序）
     */
    @SuppressWarnings("unchecked")
    public List<Entry<T>> entries() {
        List<Entry<T>> result = new ArrayList<>();
        synchronized (this) {
            stacks.forEach((k, stack) -> {
                if (!stack.isEmpty()) {
                    Registration top = stack.get(stack.size() - 1);
                    result.add(new Entry<>(k, (T) top.value, top.source));
                }
            });
        }
        result.sort(Comparator.comparing(Entry::key));
        return result;
    }

    /**
     * 生效中的条目数
     */
    public int size() {
        int count = 0;
        synchronized (this) {
            for (List<Registration> stack : stacks.values()) {
                if (!stack.isEmpty()) {
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * 监听生效值的变化（监听者里的异常只记录，不互相影响）
     *
     * @return 取消监听的句柄
     */
    public Disposable addListener(Consumer<Change<T>> listener) {
        Objects.requireNonNull(listener, "listener");
        AtomicBoolean active = new AtomicBoolean(true);
        Consumer<Change<T>> guarded = change -> {
            if (active.get()) {
                acceptQuietly(listener, change);
            }
        };
        synchronized (this) {
            listeners.add(guarded);
        }
        return () -> {
            active.set(false);
            synchronized (this) {
                listeners.remove(guarded);
            }
        };
    }

    /**
     * 接入插件注册表：之后的变化同时发到事件总线（只能接入一个注册表）
     */
    public void attach(PluginRegistry registry) {
        PluginRegistry current = this.registry;
        if (current != null && current != registry) {
            throw new IllegalStateException("命名空间已接入另一个插件注册表: " + name);
        }
        this.registry = registry;
    }

    private String normalize(String key) {
        if (key == null) {
            throw new IllegalArgumentException("条目键不能为空");
        }
        String normalized = keyNormalizer.apply(key);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("条目键不能为空白");
        }
        return normalized;
    }

    private void notify(Change<T> change) {
        List<Consumer<Change<T>>> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(listeners);
        }
        snapshot.forEach(listener -> acceptQuietly(listener, change));
        PluginRegistry target = registry;
        if (target != null) {
            target.emit(changedEvent(name), change);
        }
    }

    private static <C> void acceptQuietly(Consumer<C> listener, C change) {
        try {
            listener.accept(change);
        } catch (RuntimeException e) {
            log.warn("命名空间变化监听者异常（已隔离）: listener={}, error={}",
                    listener.getClass().getName(), e.getMessage(), e);
        }
    }
}
