package io.lumina.agent.service;

import io.lumina.agent.model.StreamChunk;
import org.junit.jupiter.api.Test;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 会话流桥接单元测试
 *
 * <p>确认卡依赖两件事：审批线程发出的事件能进入对话流；引擎的流结束时合并流必须跟着结束
 * （否则前端的连接永远不关）。取消与出错同样不能留下半开的通道。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ConversationStreamBridgeTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    private final ConversationStreamBridge bridge = new ConversationStreamBridge();

    private static StreamChunk chunk(String type) {
        return new StreamChunk(type, "{}", false);
    }

    private List<String> typesOf(Flux<StreamChunk> engine, String conversationId) {
        return bridge.mergeInto(conversationId, engine).map(StreamChunk::type).collectList().block(TIMEOUT);
    }

    @Test
    void eventsPublishedWhileTheEngineStreamsAreDeliveredInOrder() {
        Flux<StreamChunk> engine = Flux.create(sink -> {
            // 工具适配器在另一个线程里发事件；这里同步模拟"流进行中"
            assertThat(bridge.publish("c1", chunk("TOOL_APPROVAL_REQUIRED"))).isTrue();
            sink.next(chunk("REASONING"));
            assertThat(bridge.publish("c1", chunk("TOOL_APPROVAL_RESULT"))).isTrue();
            sink.complete();
        });

        assertThat(typesOf(engine, "c1")).containsExactly(
                "TOOL_APPROVAL_REQUIRED", "REASONING", "TOOL_APPROVAL_RESULT");
    }

    @Test
    void mergedStreamCompletesWhenTheEngineCompletes() {
        assertThat(typesOf(Flux.just(chunk("FINAL")), "c1")).containsExactly("FINAL");
    }

    @Test
    void engineErrorClosesTheChannelAndPropagates() {
        assertThatThrownBy(() -> typesOf(Flux.error(new IllegalStateException("boom")), "c1"))
                .hasMessage("boom");

        assertThat(bridge.publish("c1", chunk("TOOL_APPROVAL_REQUIRED"))).isFalse();
    }

    @Test
    void cancellingTheMergedStreamClosesTheChannel() {
        Disposable subscription = bridge.mergeInto("c1", Flux.never()).subscribe();

        subscription.dispose();

        assertThat(bridge.publish("c1", chunk("TOOL_APPROVAL_REQUIRED"))).isFalse();
    }

    @Test
    void withoutAConversationTheEngineFluxIsReturnedUntouched() {
        Flux<StreamChunk> engine = Flux.just(chunk("FINAL"));

        assertThat(bridge.mergeInto(null, engine)).isSameAs(engine);
        assertThat(bridge.publish(null, chunk("TOOL_APPROVAL_REQUIRED"))).isFalse();
    }

    @Test
    void publishWithoutAnOpenStreamIsNotDelivered() {
        assertThat(bridge.publish("missing", chunk("TOOL_APPROVAL_REQUIRED"))).isFalse();
    }

    @Test
    void aNewStreamForTheSameConversationTakesOver() {
        List<String> first = new CopyOnWriteArrayList<>();
        List<String> second = new CopyOnWriteArrayList<>();
        Flux<StreamChunk> firstEngine = Flux.create(sink ->
                sink.onRequest(requested -> bridge.publish("c1", chunk("BEFORE-TAKEOVER"))));

        bridge.mergeInto("c1", firstEngine).map(StreamChunk::type).subscribe(first::add);
        bridge.mergeInto("c1", Flux.never()).map(StreamChunk::type).subscribe(second::add);

        assertThat(bridge.publish("c1", chunk("AFTER-TAKEOVER"))).isTrue();

        assertThat(first).containsExactly("BEFORE-TAKEOVER");
        assertThat(second).containsExactly("AFTER-TAKEOVER");
    }
}
