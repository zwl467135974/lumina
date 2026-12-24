package io.lumina.agent.plugin;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link EffectScope} 的逆序撤销语义
 */
class EffectScopeTest {

    @Test
    void disposeRevokesEffectsInReverseOrder() {
        List<String> order = new ArrayList<>();
        EffectScope scope = new EffectScope("p");
        scope.add(() -> order.add("first"));
        scope.add(() -> order.add("second"));
        scope.add(() -> order.add("third"));

        scope.dispose();

        assertThat(order).containsExactly("third", "second", "first");
        assertThat(scope.isDisposed()).isTrue();
        assertThat(scope.size()).isZero();
    }

    @Test
    void disposeIsIdempotent() {
        int[] calls = {0};
        EffectScope scope = new EffectScope("p");
        scope.add(() -> calls[0]++);

        scope.dispose();
        scope.dispose();

        assertThat(calls[0]).isEqualTo(1);
    }

    @Test
    void effectAddedAfterDisposeIsRevokedImmediately() {
        int[] calls = {0};
        EffectScope scope = new EffectScope("p");
        scope.dispose();

        boolean accepted = scope.add(() -> calls[0]++);

        assertThat(accepted).isFalse();
        assertThat(calls[0]).isEqualTo(1);
        assertThat(scope.size()).isZero();
    }

    @Test
    void effectAddedDuringDisposeIsRevokedToo() {
        List<String> order = new ArrayList<>();
        EffectScope scope = new EffectScope("p");
        scope.add(() -> {
            order.add("outer");
            // 撤销过程中再登记：不会泄漏，随后即被撤销
            scope.add(() -> order.add("late"));
        });

        scope.dispose();

        assertThat(order).containsExactly("outer", "late");
        assertThat(scope.isDisposed()).isTrue();
    }

    @Test
    void failingEffectDoesNotStopTheOthers() {
        List<String> order = new ArrayList<>();
        EffectScope scope = new EffectScope("p");
        scope.add(() -> order.add("first"));
        scope.add(() -> {
            order.add("boom");
            throw new IllegalStateException("撤销失败");
        });
        scope.add(() -> order.add("third"));

        scope.dispose();

        assertThat(order).containsExactly("third", "boom", "first");
        assertThat(scope.isDisposed()).isTrue();
    }

    @Test
    void defaultNameFallsBackForBlankScopeName() {
        assertThat(new EffectScope(null).name()).isEqualTo("scope");
        assertThat(new EffectScope(" ").name()).isEqualTo("scope");
        assertThat(new EffectScope("plugin-x").name()).isEqualTo("plugin-x");
    }
}
