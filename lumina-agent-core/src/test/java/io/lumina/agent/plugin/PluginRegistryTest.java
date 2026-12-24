package io.lumina.agent.plugin;

import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 插件注册表内核：作用域回滚、依赖注入的反应式激活、五种事件模式
 */
class PluginRegistryTest {

    private static final String EVENT = "demo.event";

    // ---------- 作用域 ----------

    @Test
    void unloadRevokesEverythingThePluginRegistered() {
        PluginRegistry registry = new PluginRegistry();
        Namespace<String> tools = new Namespace<>("tool", String.class);
        List<String> order = new ArrayList<>();

        Disposable plugin = registry.load("p", context -> {
            context.register(tools, "t1", "v1");
            context.on(EVENT, (String payload) -> order.add("listener:" + payload));
            context.provide(String.class, "service");
            order.add("applied");
        });

        assertThat(tools.get("t1")).isEqualTo("v1");
        assertThat(tools.entries().get(0).source()).isEqualTo("p");
        assertThat(registry.service(String.class)).isEqualTo("service");
        assertThat(registry.states()).containsExactly(new PluginRegistry.PluginState("p", true, 3));

        plugin.dispose();

        assertThat(tools.get("t1")).isNull();
        assertThat(registry.service(String.class)).isNull();
        registry.emit(EVENT, "x");
        assertThat(order).containsExactly("applied");
        assertThat(registry.states()).isEmpty();
    }

    @Test
    void unloadRevokesEffectsInReverseOrder() {
        PluginRegistry registry = new PluginRegistry();
        Namespace<String> tools = new Namespace<>("tool", String.class);
        tools.attach(registry);
        List<String> changes = new ArrayList<>();

        Disposable plugin = registry.load("p", context -> {
            context.register(tools, "t1", "v1");
            context.on(Namespace.changedEvent("tool"),
                    (Object change) -> changes.add(((Namespace.Change<?>) change).type().name()));
        });

        plugin.dispose();

        // 后登记的监听先撤销：工具随后被移除，这个插件自己的监听已经不在了
        assertThat(changes).isEmpty();
        assertThat(tools.size()).isZero();
    }

    @Test
    void failingApplyRollsBackWhatWasAlreadyRegistered() {
        PluginRegistry registry = new PluginRegistry();
        Namespace<String> tools = new Namespace<>("tool", String.class);

        assertThatThrownBy(() -> registry.load("broken", context -> {
            context.register(tools, "t1", "v1");
            context.on(EVENT, (String payload) -> {
            });
            throw new IllegalStateException("装配失败");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(tools.size()).isZero();
        assertThat(registry.hasListeners(EVENT)).isFalse();
        assertThat(registry.states()).isEmpty();
    }

    @Test
    void loadingTheSameNameTwiceIsRejectedUntilUnloaded() {
        PluginRegistry registry = new PluginRegistry();
        Disposable first = registry.load("dup", context -> {
        });

        assertThatThrownBy(() -> registry.load("dup", context -> {
        })).isInstanceOf(IllegalStateException.class).hasMessageContaining("dup");

        assertThat(registry.unload("dup")).isTrue();
        assertThat(registry.unload("dup")).isFalse();
        Disposable again = registry.load("dup", context -> {
        });
        assertThat(registry.states()).extracting(PluginRegistry.PluginState::name).containsExactly("dup");

        first.dispose();
        again.dispose();
    }

    @Test
    void pluginNameDefaultsToTheClassOrTheOverriddenName() {
        PluginRegistry registry = new PluginRegistry();

        registry.load(new NamedPlugin());
        registry.load(new UnnamedPlugin());

        assertThat(registry.states()).extracting(PluginRegistry.PluginState::name)
                .containsExactly("custom-name", "UnnamedPlugin");
    }

    private static final class NamedPlugin implements Plugin {
        @Override
        public String name() {
            return "custom-name";
        }

        @Override
        public void apply(PluginContext context) {
        }
    }

    private static final class UnnamedPlugin implements Plugin {
        @Override
        public void apply(PluginContext context) {
        }
    }

    // ---------- 依赖注入 ----------

    @Test
    void injectActivatesOnceEveryDependencyIsAvailableAndDrainsBeforeTheProviderLeaves() {
        PluginRegistry registry = new PluginRegistry();
        List<String> log = new ArrayList<>();

        registry.load("dependent", context -> context.inject(
                List.of(String.class, Integer.class), ctx -> {
                    log.add("active:" + ctx.service(String.class) + "," + ctx.service(Integer.class));
                    ctx.on(EVENT, (String payload) -> log.add("heard:" + payload));
                }));
        assertThat(log).isEmpty();

        Disposable first = registry.root().provide(String.class, "s1");
        assertThat(log).isEmpty();

        Disposable second = registry.root().provide(Integer.class, 7);
        assertThat(log).containsExactly("active:s1,7");

        // 依赖方先排空：它登记的监听随之撤销
        first.dispose();
        registry.emit(EVENT, "x");
        assertThat(log).containsExactly("active:s1,7");

        // 提供者恢复 → 重新激活
        Disposable back = registry.root().provide(String.class, "s2");
        assertThat(log).containsExactly("active:s1,7", "active:s2,7");
        registry.emit(EVENT, "y");
        assertThat(log).containsExactly("active:s1,7", "active:s2,7", "heard:y");

        second.dispose();
        back.dispose();
    }

    @Test
    void injectionRunsImmediatelyWhenTheServiceAlreadyExists() {
        PluginRegistry registry = new PluginRegistry();
        List<String> seen = new ArrayList<>();
        registry.root().provide(Long.class, 42L);

        registry.load("p", context -> context.inject(Long.class, (ctx, value) -> seen.add("value=" + value)));

        assertThat(seen).containsExactly("value=42");
    }

    @Test
    void withdrawingTheEffectiveProviderDrainsDependentsThenReactivatesThemWithThePreviousOne() {
        PluginRegistry registry = new PluginRegistry();
        List<String> log = new ArrayList<>();
        registry.root().provide(String.class, "a");
        Disposable shadow = registry.root().provide(String.class, "b");

        registry.load("p", context -> context.inject(String.class, (ctx, value) -> {
            log.add("active:" + value);
            ctx.on(EVENT, (String payload) -> log.add("heard:" + payload));
        }));
        assertThat(log).containsExactly("active:b");

        // 撤回生效的提供者：先排空依赖方，再露出前一个，依赖方按新的提供者重新激活
        shadow.dispose();
        assertThat(log).containsExactly("active:b", "active:a");
        registry.emit(EVENT, "x");
        assertThat(log).containsExactly("active:b", "active:a", "heard:x");
    }

    @Test
    void withdrawingAShadowedProviderDoesNotDrainDependents() {
        PluginRegistry registry = new PluginRegistry();
        List<String> log = new ArrayList<>();
        Disposable original = registry.root().provide(String.class, "a");
        Disposable shadow = registry.root().provide(String.class, "b");

        registry.load("p", context -> context.inject(String.class, (ctx, value) -> {
            log.add("active:" + value);
            ctx.on(EVENT, (String payload) -> log.add("heard:" + payload));
        }));
        assertThat(log).containsExactly("active:b");

        // 撤回被盖住的那个提供者：依赖方看到的服务没变，不排空
        original.dispose();
        registry.emit(EVENT, "x");
        assertThat(log).containsExactly("active:b", "heard:x");

        // 被盖住的提供者已经撤回：最后一个提供者走了之后没有可以露出的，依赖方排空后不再激活
        shadow.dispose();
        registry.emit(EVENT, "y");
        assertThat(log).containsExactly("active:b", "heard:x");
        assertThat(registry.service(String.class)).isNull();
    }

    @Test
    void entriesRegisteredInsideAnInjectionCallbackAreAttributedToThePlugin() {
        PluginRegistry registry = new PluginRegistry();
        Namespace<String> tools = new Namespace<>("tool", String.class);
        Disposable service = registry.root().provide(String.class, "s");
        registry.load("tool-contributor", context ->
                context.inject(String.class, (ctx, value) -> ctx.register(tools, "util.x", "v")));

        assertThat(tools.entries()).extracting(Namespace.Entry::source).containsExactly("tool-contributor");
        // 注入回调里登记的 effect 计入插件名下：依赖声明本身 1 个 + 回调里登记的 1 个
        assertThat(registry.states()).containsExactly(new PluginRegistry.PluginState("tool-contributor", true, 2));

        // 服务撤回：依赖方排空，回调里登记的那个随之撤销，只剩依赖声明
        service.dispose();
        assertThat(registry.states()).containsExactly(new PluginRegistry.PluginState("tool-contributor", true, 1));
    }

    @Test
    void unloadingAPluginCancelsItsInjections() {
        PluginRegistry registry = new PluginRegistry();
        List<String> log = new ArrayList<>();
        Disposable provider = registry.root().provide(String.class, "s");

        registry.load("p", context -> context.inject(String.class, (ctx, value) -> {
            log.add("active");
            ctx.on(EVENT, (String payload) -> log.add("heard"));
        }));
        registry.emit(EVENT, "x");
        assertThat(log).containsExactly("active", "heard");

        // 卸载插件：依赖声明与激活期间登记的效果一并撤销
        registry.unload("p");
        log.clear();
        registry.emit(EVENT, "y");
        provider.dispose();
        registry.root().provide(String.class, "s2");
        registry.emit(EVENT, "z");
        assertThat(log).isEmpty();
    }

    @Test
    void cancellingAnInjectionDisposesItsEffectsAndStopsReactivation() {
        PluginRegistry registry = new PluginRegistry();
        List<String> log = new ArrayList<>();
        Disposable provider = registry.root().provide(String.class, "s");
        Disposable inject = registry.root().inject(String.class, (ctx, value) -> {
            log.add("active");
            ctx.on(EVENT, (String payload) -> log.add("heard"));
        });
        assertThat(log).containsExactly("active");

        inject.dispose();
        registry.emit(EVENT, "x");
        provider.dispose();
        registry.root().provide(String.class, "s2");

        assertThat(log).containsExactly("active");
        assertThat(registry.hasListeners(EVENT)).isFalse();
    }

    @Test
    void failingActivationCallbackRollsBackItsEffectsAndRetriesLater() {
        PluginRegistry registry = new PluginRegistry();
        List<String> log = new ArrayList<>();
        int[] attempts = {0};
        Disposable provider = registry.root().provide(String.class, "s");

        registry.load("p", context -> context.inject(String.class, (ctx, value) -> {
            attempts[0]++;
            ctx.on(EVENT, (String payload) -> log.add("heard"));
            if (attempts[0] == 1) {
                throw new IllegalStateException("第一次激活失败");
            }
        }));
        assertThat(registry.hasListeners(EVENT)).isFalse();

        // 提供者撤回再恢复 → 再次尝试激活
        provider.dispose();
        registry.root().provide(String.class, "s2");
        registry.emit(EVENT, "x");

        assertThat(attempts[0]).isEqualTo(2);
        assertThat(log).containsExactly("heard");
    }

    @Test
    void servicesProvidedOnADisposedScopeAreWithdrawnAtOnce() {
        PluginRegistry registry = new PluginRegistry();
        registry.disposeAll();

        registry.root().provide(String.class, "late");

        assertThat(registry.service(String.class)).isNull();
        assertThat(registry.serviceKeys()).isEmpty();
    }

    // ---------- 事件总线 ----------

    @Test
    void emitCallsEveryHandlerInRegistrationOrderAndIsolatesFailures() {
        PluginRegistry registry = new PluginRegistry();
        List<String> calls = new ArrayList<>();
        registry.root().on(EVENT, (String payload) -> calls.add("first:" + payload));
        registry.root().on(EVENT, (String payload) -> {
            calls.add("boom");
            throw new IllegalStateException("处理器出错");
        });
        registry.root().on(EVENT, (String payload) -> calls.add("third:" + payload));

        registry.emit(EVENT, "x");

        assertThat(calls).containsExactly("first:x", "boom", "third:x");
    }

    @Test
    void onceHandlersFireOnlyOnceAndPriorityRunsAhead() {
        PluginRegistry registry = new PluginRegistry();
        List<String> calls = new ArrayList<>();
        registry.root().on(EVENT, (String payload) -> calls.add("normal:" + payload));
        registry.root().once(EVENT, (String payload) -> calls.add("once:" + payload));
        registry.root().on(EVENT, PluginRegistry.PRIORITY_HIGH, (String payload) -> calls.add("high:" + payload));

        registry.emit(EVENT, "1");
        registry.emit(EVENT, "2");

        assertThat(calls).containsExactly("high:1", "normal:1", "once:1", "high:2", "normal:2");
    }

    @Test
    void waterfallPassesTheValueThroughEveryHandler() {
        PluginRegistry registry = new PluginRegistry();
        registry.root().onWaterfall(EVENT, (String value, Function<String, String> next) -> next.apply(value + "+a"));
        registry.root().onWaterfall(EVENT, (String value, Function<String, String> next) -> next.apply(value + "+b"));

        assertThat(registry.waterfall(EVENT, "x")).isEqualTo("x+a+b");
        assertThat(registry.waterfall("nobody-listens", "x")).isEqualTo("x");
    }

    @Test
    void waterfallShortCircuitsWhenAHandlerSkipsNext() {
        PluginRegistry registry = new PluginRegistry();
        List<String> seen = new ArrayList<>();
        registry.root().onWaterfall(EVENT, (String value, Function<String, String> next) -> {
            seen.add("first");
            return next.apply(value + "+a");
        });
        registry.root().onWaterfall(EVENT, (String value, Function<String, String> next) -> {
            seen.add("policy");
            return "blocked";
        });
        registry.root().onWaterfall(EVENT, (String value, Function<String, String> next) -> {
            seen.add("last");
            return next.apply(value);
        });

        assertThat(registry.waterfall(EVENT, "x")).isEqualTo("blocked");
        assertThat(seen).containsExactly("first", "policy");
    }

    @Test
    void highPriorityWaterfallHandlerSeesTheValueFirst() {
        PluginRegistry registry = new PluginRegistry();
        registry.root().onWaterfall(EVENT, (String value, Function<String, String> next) -> next.apply(value.toUpperCase()));
        registry.root().onWaterfall(EVENT, PluginRegistry.PRIORITY_HIGH, (String value, Function<String, String> next) -> next.apply(value.trim()));

        assertThat(registry.waterfall(EVENT, " x ")).isEqualTo("X");
    }

    @Test
    void waterfallPropagatesHandlerFailures() {
        PluginRegistry registry = new PluginRegistry();
        registry.root().onWaterfall(EVENT, (String value, Function<String, String> next) -> {
            throw new Exception("checked");
        });

        assertThatThrownBy(() -> registry.waterfall(EVENT, "x"))
                .isInstanceOf(PluginException.class)
                .hasCauseInstanceOf(Exception.class);
    }

    @Test
    void bailReturnsTheFirstNonNullResultAndStops() {
        PluginRegistry registry = new PluginRegistry();
        List<String> calls = new ArrayList<>();
        registry.root().onBail(EVENT, (String payload) -> {
            calls.add("first");
            return null;
        });
        registry.root().onBail(EVENT, (String payload) -> {
            calls.add("second");
            return "decided";
        });
        registry.root().onBail(EVENT, (String payload) -> {
            calls.add("third");
            return "never";
        });

        assertThat(registry.<String, String>bail(EVENT, "x")).isEqualTo("decided");
        assertThat(calls).containsExactly("first", "second");
        assertThat(registry.<String, String>bail("nobody", "x")).isNull();
    }

    @Test
    void bailRejectsAsynchronousResults() {
        PluginRegistry registry = new PluginRegistry();
        registry.root().onBail(EVENT, (String payload) -> Mono.just("later"));

        assertThatThrownBy(() -> registry.<String, String>bail(EVENT, "x"))
                .isInstanceOf(PluginException.class)
                .hasMessageContaining("serial");
    }

    @Test
    void bailPropagatesHandlerFailures() {
        PluginRegistry registry = new PluginRegistry();
        registry.root().onBail(EVENT, (String payload) -> {
            throw new IllegalStateException("boom");
        });

        assertThatThrownBy(() -> registry.<String, String>bail(EVENT, "x"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void serialAwaitsEachHandlerAndStopsAtTheFirstResult() {
        PluginRegistry registry = new PluginRegistry();
        List<String> calls = new ArrayList<>();
        registry.root().onBail(EVENT, (String payload) -> {
            calls.add("first");
            return CompletableFuture.completedFuture((String) null);
        });
        registry.root().onBail(EVENT, (String payload) -> Mono.fromCallable(() -> {
            calls.add("second");
            return "async";
        }));
        registry.root().onBail(EVENT, (String payload) -> {
            calls.add("third");
            return "never";
        });

        assertThat(registry.<String, String>serial(EVENT, "x").block()).isEqualTo("async");
        assertThat(calls).containsExactly("first", "second");
    }

    @Test
    void serialIsEmptyWhenNobodyProducesAResult() {
        PluginRegistry registry = new PluginRegistry();
        registry.root().onBail(EVENT, (String payload) -> null);

        assertThat(registry.<String, String>serial(EVENT, "x").block()).isNull();
    }

    @Test
    void serialPropagatesHandlerFailures() {
        PluginRegistry registry = new PluginRegistry();
        registry.root().onBail(EVENT, (String payload) -> Mono.error(new IllegalStateException("remote down")));

        assertThatThrownBy(() -> registry.<String, String>serial(EVENT, "x").block())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("remote down");
    }

    @Test
    void parallelCollectsEveryNonNullResultAndFailsTogether() {
        PluginRegistry registry = new PluginRegistry();
        registry.root().onParallel(EVENT, (String payload) -> Mono.just("a"));
        registry.root().onParallel(EVENT, (String payload) -> CompletableFuture.completedFuture("b"));
        registry.root().onParallel(EVENT, (String payload) -> null);
        registry.root().onParallel(EVENT, (String payload) -> "c");

        assertThat(registry.<String, String>parallel(EVENT, "x").block()).containsExactlyInAnyOrder("a", "b", "c");

        registry.root().onParallel(EVENT, (String payload) -> Mono.error(new IllegalStateException("one failed")));
        assertThatThrownBy(() -> registry.<String, String>parallel(EVENT, "x").block())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("one failed");
    }

    @Test
    void asyncHandlersAreNotInvokedBeforeSubscription() {
        PluginRegistry registry = new PluginRegistry();
        int[] calls = {0};
        registry.root().onBail(EVENT, (String payload) -> {
            calls[0]++;
            return "x";
        });

        Mono<String> pending = registry.<String, String>serial(EVENT, "x");

        assertThat(calls[0]).isZero();
        pending.block();
        assertThat(calls[0]).isEqualTo(1);
    }

    @Test
    void handlersRegisteredDuringDispatchDoNotJoinTheCurrentRound() {
        PluginRegistry registry = new PluginRegistry();
        List<String> calls = new ArrayList<>();
        registry.root().on(EVENT, (String payload) -> {
            calls.add("first");
            registry.root().on(EVENT, (String p) -> calls.add("late"));
        });

        registry.emit(EVENT, "1");
        registry.emit(EVENT, "2");

        assertThat(calls).containsExactly("first", "first", "late");
    }

    @Test
    void disposeAllUnloadsPluginsInReverseLoadOrderAndRevokesRootServices() {
        PluginRegistry registry = new PluginRegistry();
        List<String> order = new ArrayList<>();
        registry.load("a", context -> context.on(EVENT, (Consumer<String>) payload -> order.add("a")));
        registry.load("b", context -> context.on(EVENT, (Consumer<String>) payload -> order.add("b")));
        registry.root().provide(String.class, "s");

        registry.disposeAll();
        registry.emit(EVENT, "x");

        assertThat(order).isEmpty();
        assertThat(registry.states()).isEmpty();
        assertThat(registry.service(String.class)).isNull();
        assertThat(registry.events()).isEmpty();
    }
}
