package io.lumina.agent.plugin;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link Namespace} 的登记 / 覆盖 / 露出 / 变化通知
 */
class NamespaceTest {

    private final Namespace<String> ns = new Namespace<>("demo", String.class, Namespace::lowercase);

    @Test
    void registerThenDisposeRemovesTheEntry() {
        Disposable handle = ns.register("Alpha", "first", "a");

        assertThat(ns.get("ALPHA")).isEqualTo("first");
        assertThat(ns.keys()).containsExactly("alpha");
        assertThat(ns.entries()).containsExactly(new Namespace.Entry<>("alpha", "first", "a"));

        handle.dispose();

        assertThat(ns.get("alpha")).isNull();
        assertThat(ns.size()).isZero();
    }

    @Test
    void disposingARegistrationTwiceIsHarmless() {
        AtomicInteger removed = new AtomicInteger();
        ns.addListener(change -> {
            if (change.type() == Namespace.ChangeType.REMOVED) {
                removed.incrementAndGet();
            }
        });
        Disposable handle = ns.register("a", "v", "s");

        handle.dispose();
        handle.dispose();

        assertThat(removed.get()).isEqualTo(1);
    }

    @Test
    void laterRegistrationWinsAndEarlierOneResurfacesWhenItIsDisposed() {
        List<Namespace.Change<String>> changes = new ArrayList<>();
        ns.addListener(changes::add);
        Disposable first = ns.register("k", "v1", "one");
        Disposable second = ns.register("k", "v2", "two");

        assertThat(ns.get("k")).isEqualTo("v2");
        assertThat(ns.entries()).containsExactly(new Namespace.Entry<>("k", "v2", "two"));

        // 撤销生效的那一次：露出前一次
        second.dispose();
        assertThat(ns.get("k")).isEqualTo("v1");

        // 撤销被覆盖的那一次不影响生效值
        first.dispose();
        assertThat(ns.get("k")).isNull();

        assertThat(changes).extracting(Namespace.Change::type).containsExactly(
                Namespace.ChangeType.ADDED, Namespace.ChangeType.UPDATED,
                Namespace.ChangeType.UPDATED, Namespace.ChangeType.REMOVED);
        Namespace.Change<String> resurfaced = changes.get(2);
        assertThat(resurfaced.value()).isEqualTo("v1");
        assertThat(resurfaced.previous()).isEqualTo("v2");
        assertThat(resurfaced.source()).isEqualTo("one");
    }

    @Test
    void removingShadowedRegistrationEmitsNoChange() {
        List<Namespace.Change<String>> changes = new ArrayList<>();
        ns.addListener(changes::add);
        Disposable first = ns.register("k", "v1", "one");
        ns.register("k", "v2", "two");
        changes.clear();

        first.dispose();

        assertThat(changes).isEmpty();
        assertThat(ns.get("k")).isEqualTo("v2");
    }

    @Test
    void removeByKeyClearsEveryRegistration() {
        ns.register("k", "v1", "one");
        ns.register("k", "v2", "two");

        assertThat(ns.remove("K")).isTrue();

        assertThat(ns.get("k")).isNull();
        assertThat(ns.remove("k")).isFalse();
    }

    @Test
    void entriesAreSortedByKeyAndKeysAreCaseInsensitive() {
        ns.register("zeta", "z", "s");
        ns.register("Alpha", "a", "s");
        ns.register("mike", "m", "s");

        assertThat(ns.keys()).containsExactly("alpha", "mike", "zeta");
        assertThat(ns.entries()).extracting(Namespace.Entry::key).containsExactly("alpha", "mike", "zeta");
    }

    @Test
    void caseSensitiveNamespaceKeepsDistinctKeys() {
        Namespace<String> tools = new Namespace<>("tool", String.class);

        tools.register("util.Get", "upper", "s");
        tools.register("util.get", "lower", "s");

        assertThat(tools.size()).isEqualTo(2);
        assertThat(tools.get("util.GET")).isNull();
    }

    @Test
    void failingListenerDoesNotAffectTheOthers() {
        AtomicInteger notified = new AtomicInteger();
        ns.addListener(change -> {
            throw new IllegalStateException("监听者出错");
        });
        ns.addListener(change -> notified.incrementAndGet());

        ns.register("k", "v", "s");

        assertThat(notified.get()).isEqualTo(1);
    }

    @Test
    void listenerHandleStopsNotifications() {
        AtomicInteger notified = new AtomicInteger();
        Disposable listen = ns.addListener(change -> notified.incrementAndGet());

        ns.register("a", "1", "s");
        listen.dispose();
        ns.register("b", "2", "s");

        assertThat(notified.get()).isEqualTo(1);
    }

    @Test
    void changesReachTheEventBusOnceAttached() {
        PluginRegistry registry = new PluginRegistry();
        List<Object> seen = new ArrayList<>();
        registry.root().on(Namespace.changedEvent("demo"), (Object change) -> seen.add(change));
        ns.attach(registry);

        ns.register("k", "v", "s");

        assertThat(seen).hasSize(1);
        assertThat(seen.get(0)).isInstanceOf(Namespace.Change.class);
    }

    @Test
    void namespaceCannotAttachToTwoRegistries() {
        ns.attach(new PluginRegistry());

        assertThatThrownBy(() -> ns.attach(new PluginRegistry()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("demo");
    }

    @Test
    void blankKeysAreRejected() {
        assertThatThrownBy(() -> ns.register(null, "v", "s")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ns.register("  ", "v", "s")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ns.register("k", null, "s")).isInstanceOf(NullPointerException.class);
    }
}
