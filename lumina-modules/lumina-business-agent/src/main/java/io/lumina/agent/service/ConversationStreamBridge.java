package io.lumina.agent.service;

import io.lumina.agent.model.StreamChunk;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 会话流桥接：把对话流之外产生的事件并入该会话的流式响应
 *
 * <p>工具审批发生在工具适配器的前置段（另一个线程、另一条调用栈），引擎的流对此一无所知。
 * 流式入口用 {@link #mergeInto} 为当前会话打开一条通道并与引擎的流合并；审批端口在登记请求、
 * 拿到结果时 {@link #publish}，前端就能在对话里看到确认卡，而不必只靠通知。
 *
 * <p>生命周期跟着引擎的流走：订阅时才打开通道（没人订阅就不会留下半开的通道），引擎的流完成、
 * 出错或被取消时关闭，合并流随之完成。同一个会话同时只保留一条通道：新流打开时旧通道直接完成，
 * 事件只会进到最新的那条流。
 *
 * <p>没有会话的入口（OpenAI 兼容、A2A）不打开通道，{@link #publish} 找不到通道时返回 false，
 * 调用方不必判空。发布失败（通道已关闭、下游已取消）只记日志，绝不影响审批本身的结果。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
public class ConversationStreamBridge {

    private final Map<String, Sinks.Many<StreamChunk>> channels = new ConcurrentHashMap<>();

    /**
     * 把会话的事件通道并入引擎的流；没有会话时原样返回引擎的流
     */
    public Flux<StreamChunk> mergeInto(String conversationId, Flux<StreamChunk> engineFlux) {
        if (conversationId == null) {
            return engineFlux;
        }
        // 引擎的流一结束（完成 / 出错 / 被取消）就关通道，否则合并流会因为等它而永远不完成。
        // 通道先订阅：引擎若在订阅时同步发出工具调用，事件也不会丢
        return Flux.defer(() -> open(conversationId))
                .mergeWith(engineFlux.doFinally(signalType -> close(conversationId)));
    }

    /**
     * 向会话的事件通道发布一个片段
     *
     * @return 是否有通道接收了事件；会话没有打开中的流时为 false
     */
    public boolean publish(String conversationId, StreamChunk chunk) {
        if (conversationId == null) {
            return false;
        }
        Sinks.Many<StreamChunk> sink = channels.get(conversationId);
        if (sink == null) {
            return false;
        }
        Sinks.EmitResult result = sink.tryEmitNext(chunk);
        if (result.isFailure()) {
            log.debug("会话事件未送达（流已结束或已取消）: conversationId={}, type={}, result={}",
                    conversationId, chunk.type(), result);
            return false;
        }
        return true;
    }

    private Flux<StreamChunk> open(String conversationId) {
        Sinks.Many<StreamChunk> sink = Sinks.many().unicast().onBackpressureBuffer();
        Sinks.Many<StreamChunk> previous = channels.put(conversationId, sink);
        if (previous != null) {
            previous.tryEmitComplete();
        }
        // 旧通道被接管而结束时，只能清理它自己，不能把刚接管的新通道一并关掉
        return sink.asFlux().doFinally(signalType -> close(conversationId, sink));
    }

    private void close(String conversationId) {
        close(conversationId, channels.get(conversationId));
    }

    private void close(String conversationId, Sinks.Many<StreamChunk> sink) {
        if (sink != null && channels.remove(conversationId, sink)) {
            sink.tryEmitComplete();
        }
    }
}
