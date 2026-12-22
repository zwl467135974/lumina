package io.lumina.agent.event;

import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.AllToolsDeniedEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.ModelCallStartEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.event.TextBlockStartEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockEndEvent;
import io.agentscope.core.event.ThinkingBlockStartEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallEndEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultStartEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatUsage;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AgentEventTranslator / StreamChunkProjector 单元测试（AgentScope 细粒度事件 → Lumina 事件 → 旧协议分片）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class AgentEventTranslatorTest {

    private final AgentEventTranslator translator = new AgentEventTranslator();

    private List<StreamChunk> chunks(io.agentscope.core.event.AgentEvent... events) {
        List<StreamChunk> out = new ArrayList<>();
        for (io.agentscope.core.event.AgentEvent event : events) {
            for (AgentEvent translated : translator.translate(event)) {
                StreamChunk chunk = StreamChunkProjector.project(translated);
                if (chunk != null) {
                    out.add(chunk);
                }
            }
        }
        return out;
    }

    private static List<String> types(List<StreamChunk> chunks) {
        return chunks.stream().map(StreamChunk::type).toList();
    }

    private static List<StreamChunk> projectAll(List<AgentEvent> events) {
        return events.stream().map(StreamChunkProjector::project).filter(Objects::nonNull).toList();
    }

    // ==================== 正文块 ====================

    @Test
    void textBlockTranslatesToTextMessageWithSharedIdAndDeltasAreNotRepeated() {
        List<AgentEvent> events = new ArrayList<>();
        events.addAll(translator.translate(new TextBlockStartEvent("r1", "text")));
        events.addAll(translator.translate(new TextBlockDeltaEvent("r1", "text", "你好")));
        events.addAll(translator.translate(new TextBlockDeltaEvent("r1", "text", "，世界")));
        events.addAll(translator.translate(new TextBlockEndEvent("r1", "text")));

        assertThat(events).hasSize(4);
        AgentEvent.TextMessageStart start = (AgentEvent.TextMessageStart) events.get(0);
        assertThat(start.role()).isEqualTo("assistant");
        // AgentScope 的块 ID 恒为 "text"，翻译器必须为每个块实例生成唯一 messageId
        assertThat(start.messageId()).startsWith("text-1");
        assertThat(((AgentEvent.TextMessageContent) events.get(1)).messageId()).isEqualTo(start.messageId());
        assertThat(((AgentEvent.TextMessageContent) events.get(2)).messageId()).isEqualTo(start.messageId());
        assertThat(((AgentEvent.TextMessageContent) events.get(1)).last()).isFalse();
        assertThat(((AgentEvent.TextMessageEnd) events.get(3)).messageId()).isEqualTo(start.messageId());

        List<StreamChunk> chunks = projectAll(events);
        assertThat(types(chunks)).containsExactly(StreamEventType.TEXT_CHUNK, StreamEventType.TEXT_CHUNK);
        assertThat(chunks.get(0).content()).isEqualTo("你好");
        assertThat(chunks.get(1).content()).isEqualTo("，世界");
    }

    @Test
    void secondTextBlockGetsFreshMessageIdEvenThoughBlockIdIsConstant() {
        List<AgentEvent> events = new ArrayList<>();
        events.addAll(translator.translate(new TextBlockStartEvent("r1", "text")));
        events.addAll(translator.translate(new TextBlockEndEvent("r1", "text")));
        events.addAll(translator.translate(new TextBlockStartEvent("r1", "text")));

        assertThat(((AgentEvent.TextMessageStart) events.get(0)).messageId())
                .isNotEqualTo(((AgentEvent.TextMessageStart) events.get(2)).messageId());
    }

    @Test
    void agentResultReusesStreamedTextMessageIdAndProjectsToFinalWithTokenUsage() {
        chunks(new TextBlockStartEvent("r1", "text"),
                new TextBlockDeltaEvent("r1", "text", "最终回答"),
                new TextBlockEndEvent("r1", "text"));

        Msg result = Msg.builder().role(MsgRole.ASSISTANT).textContent("最终回答")
                .usage(ChatUsage.builder().inputTokens(11).outputTokens(22).build())
                .build();
        List<AgentEvent> events = translator.translate(new AgentResultEvent(result));

        assertThat(events).hasSize(1);
        AgentEvent.TextMessageContent content = (AgentEvent.TextMessageContent) events.get(0);
        assertThat(content.messageId()).isEqualTo("text-1");
        assertThat(content.delta()).isEqualTo("最终回答");
        assertThat(content.last()).isTrue();
        assertThat(content.tokenUsage().getPromptTokens()).isEqualTo(11);
        assertThat(content.tokenUsage().getCompletionTokens()).isEqualTo(22);

        StreamChunk chunk = StreamChunkProjector.project(content);
        assertThat(chunk.type()).isEqualTo(StreamEventType.FINAL);
        assertThat(chunk.content()).isEqualTo("最终回答");
        assertThat(chunk.last()).isTrue();
        assertThat(chunk.tokenUsage().getPromptTokens()).isEqualTo(11L);
    }

    @Test
    void agentResultWithoutStreamedTextGetsFreshMessageId() {
        Msg result = Msg.builder().role(MsgRole.ASSISTANT).textContent("直接给出的回答").build();

        List<AgentEvent> events = translator.translate(new AgentResultEvent(result));

        AgentEvent.TextMessageContent content = (AgentEvent.TextMessageContent) events.get(0);
        assertThat(content.messageId()).isEqualTo("result-1");
        assertThat(StreamChunkProjector.project(content).type()).isEqualTo(StreamEventType.FINAL);
    }

    @Test
    void agentResultDifferentFromStreamedTextIsNotTreatedAsReplay() {
        chunks(new TextBlockStartEvent("r1", "text"),
                new TextBlockDeltaEvent("r1", "text", "流式内容"),
                new TextBlockEndEvent("r1", "text"));

        List<AgentEvent> events = translator.translate(
                new AgentResultEvent(Msg.builder().role(MsgRole.ASSISTANT).textContent("后处理后的回答").build()));

        assertThat(((AgentEvent.TextMessageContent) events.get(0)).messageId()).isEqualTo("result-1");
    }

    @Test
    void nullOrEmptyTextIsTolerated() {
        assertThat(translator.translate(null)).isEmpty();
        List<AgentEvent> events = translator.translate(new AgentResultEvent(null));
        assertThat(((AgentEvent.TextMessageContent) events.get(0)).delta()).isEmpty();
        assertThat(translator.translate(new TextBlockDeltaEvent("r1", "text", ""))).isEmpty();
        assertThat(translator.translate(new TextBlockDeltaEvent("r1", "text", null))).isEmpty();
    }

    // ==================== 思考块 ====================

    @Test
    void thinkingBlockTranslatesToReasoningLifecycleAndReasoningChunks() {
        List<AgentEvent> events = new ArrayList<>();
        events.addAll(translator.translate(new ThinkingBlockStartEvent("r1", "thinking")));
        events.addAll(translator.translate(new ThinkingBlockDeltaEvent("r1", "thinking", "先查时间")));
        events.addAll(translator.translate(new ThinkingBlockEndEvent("r1", "thinking")));

        assertThat(events).extracting(AgentEvent::type).containsExactly(
                "REASONING_START", "REASONING_MESSAGE_START", "REASONING_MESSAGE_CONTENT",
                "REASONING_MESSAGE_END", "REASONING_END");
        String id = ((AgentEvent.ReasoningStart) events.get(0)).messageId();
        assertThat(((AgentEvent.ReasoningMessageContent) events.get(2)).messageId()).isEqualTo(id);
        assertThat(((AgentEvent.ReasoningMessageContent) events.get(2)).last()).isFalse();

        List<StreamChunk> chunks = projectAll(events);
        assertThat(types(chunks)).containsExactly(StreamEventType.REASONING_CHUNK);
        assertThat(chunks.get(0).content()).isEqualTo("先查时间");
    }

    @Test
    void thinkingDeltaWithoutStartSynthesizesLifecycle() {
        List<AgentEvent> events = translator.translate(new ThinkingBlockDeltaEvent("r1", "thinking", "思考"));

        assertThat(events).extracting(AgentEvent::type)
                .containsExactly("REASONING_START", "REASONING_MESSAGE_START", "REASONING_MESSAGE_CONTENT");
    }

    @Test
    void endWithoutStartIsIgnored() {
        assertThat(translator.translate(new TextBlockEndEvent("r1", "text"))).isEmpty();
        assertThat(translator.translate(new ThinkingBlockEndEvent("r1", "thinking"))).isEmpty();
    }

    // ==================== 工具调用与工具结果 ====================

    @Test
    void toolCallLifecycleTranslatesToJsonPayloadChunks() {
        List<StreamChunk> chunks = chunks(
                new ToolCallStartEvent("r1", "call-1", "getCurrentTime"),
                new ToolCallDeltaEvent("r1", "call-1", "getCurrentTime", "{\"tz\":"),
                new ToolCallDeltaEvent("r1", "call-1", "getCurrentTime", "\"Asia/Shanghai\"}"),
                new ToolCallEndEvent("r1", "call-1", "getCurrentTime"));

        assertThat(types(chunks)).containsExactly(
                StreamEventType.TOOL_CALL_START, StreamEventType.TOOL_CALL_ARGS,
                StreamEventType.TOOL_CALL_ARGS, StreamEventType.TOOL_CALL_END);
        assertThat(chunks.get(0).last()).isFalse();
        ToolEventPayload start = ToolEventPayload.parse(null, chunks.get(0).content());
        assertThat(start.toolCallId()).isEqualTo("call-1");
        assertThat(start.toolCallName()).isEqualTo("getCurrentTime");
        assertThat(ToolEventPayload.parse(null, chunks.get(1).content()).delta()).isEqualTo("{\"tz\":");
        assertThat(ToolEventPayload.parse(null, chunks.get(3).content()).toolCallId()).isEqualTo("call-1");
    }

    @Test
    void toolResultAccumulatesTextDeltasAndEmitsResultOnce() {
        List<AgentEvent> events = new ArrayList<>();
        for (io.agentscope.core.event.AgentEvent event : List.of(
                new ToolResultStartEvent("r1", "call-1", "getCurrentTime"),
                new ToolResultTextDeltaEvent("r1", "call-1", "getCurrentTime", "{\"time\":"),
                new ToolResultTextDeltaEvent("r1", "call-1", "getCurrentTime", "\"09:38\"}"),
                new ToolResultEndEvent("r1", "call-1", "getCurrentTime", ToolResultState.SUCCESS))) {
            events.addAll(translator.translate(event));
        }

        assertThat(events).extracting(AgentEvent::type).containsExactly(
                "CUSTOM", "CUSTOM", "TOOL_CALL_RESULT");
        assertThat(((AgentEvent.Custom) events.get(0)).name()).isEqualTo(AgentEventTranslator.TOOL_RESULT_CHUNK);
        AgentEvent.ToolCallResult result = (AgentEvent.ToolCallResult) events.get(2);
        assertThat(result.toolCallId()).isEqualTo("call-1");
        assertThat(result.content()).isEqualTo("{\"time\":\"09:38\"}");

        StreamChunk chunk = StreamChunkProjector.project(result);
        assertThat(chunk.type()).isEqualTo(StreamEventType.TOOL_RESULT);
        ToolEventPayload payload = ToolEventPayload.parse(null, chunk.content());
        assertThat(payload.toolCallId()).isEqualTo("call-1");
        assertThat(payload.content()).isEqualTo("{\"time\":\"09:38\"}");
    }

    @Test
    void toolResultEndWithoutDeltasYieldsEmptyContent() {
        List<StreamChunk> chunks = chunks(
                new ToolResultEndEvent("r1", "call-9", "noop", ToolResultState.ERROR));

        assertThat(types(chunks)).containsExactly(StreamEventType.TOOL_RESULT);
        assertThat(ToolEventPayload.parse(null, chunks.get(0).content()).content()).isEmpty();
    }

    // ==================== 子 Agent ====================

    @Test
    void subagentTextBecomesProcessAndItsResultIsNeverFinal() {
        List<StreamChunk> chunks = new ArrayList<>(chunks(
                new TextBlockDeltaEvent("r1", "text", "子 Agent 的中间文本").withSource("worker-1"),
                new TextBlockEndEvent("r1", "text").withSource("worker-1")));
        Msg childResult = Msg.builder().role(MsgRole.ASSISTANT).textContent("子 Agent 的返回").build();
        chunks.addAll(chunks(new AgentResultEvent(childResult).withSource("worker-1")));

        assertThat(types(chunks)).containsExactly(
                StreamEventType.REASONING_CHUNK, AgentEventTranslator.SUBAGENT_RESULT);
        assertThat(chunks.get(0).content()).isEqualTo("子 Agent 的中间文本");
        assertThat(chunks.get(1).content()).isEqualTo("子 Agent 的返回");
    }

    @Test
    void subagentEventsDoNotDisturbParentTextBlockState() {
        chunks(new TextBlockDeltaEvent("r1", "text", "子 Agent 的文本").withSource("worker-1"));
        chunks(new TextBlockStartEvent("r1", "text"),
                new TextBlockDeltaEvent("r1", "text", "父 Agent 的回答"),
                new TextBlockEndEvent("r1", "text"));
        Msg parentResult = Msg.builder().role(MsgRole.ASSISTANT).textContent("父 Agent 的回答").build();

        List<AgentEvent> events = translator.translate(new AgentResultEvent(parentResult));

        // 父 Agent 的终态与其流式正文一致 → 复用正文块 ID
        assertThat(((AgentEvent.TextMessageContent) events.get(0)).messageId()).isEqualTo("text-1");
    }

    @Test
    void subagentToolCallIdsArePrefixed() {
        List<AgentEvent> events = translator.translate(
                new ToolCallStartEvent("r1", "call-1", "search").withSource("worker-1"));

        assertThat(((AgentEvent.ToolCallStart) events.get(0)).toolCallId()).isEqualTo("worker-1:call-1");
    }

    // ==================== 控制事件 ====================

    @Test
    void controlEventsTranslateToCustomWithTypeName() {
        List<AgentEvent> events = translator.translate(new ExceedMaxItersEvent("r1", 5, 5));
        assertThat(((AgentEvent.Custom) events.get(0)).name()).isEqualTo("EXCEED_MAX_ITERS");
        assertThat(StreamChunkProjector.project(events.get(0)).content()).isEqualTo("maxIters=5, currentIter=5");

        List<AgentEvent> denied = translator.translate(new AllToolsDeniedEvent(
                List.of(ToolUseBlock.builder().id("c1").name("deleteFile").build())));
        assertThat(((AgentEvent.Custom) denied.get(0)).name()).isEqualTo("ALL_TOOLS_DENIED");
        assertThat(StreamChunkProjector.project(denied.get(0)).content()).isEqualTo("deleteFile");
    }

    @Test
    void lifecycleEventsProduceNoOutput() {
        assertThat(translator.translate(
                new io.agentscope.core.event.AgentStartEvent(null, "r1", "assistant"))).isEmpty();
        assertThat(translator.translate(new ModelCallStartEvent("r1"))).isEmpty();
        assertThat(translator.translate(new ModelCallEndEvent("r1", null))).isEmpty();
    }

    @Test
    void normalizeIgnoresLineBreaksUsedToJoinTextBlocks() {
        assertThat(AgentEventTranslator.normalize("a\r\nb\nc")).isEqualTo("abc");
        assertThat(AgentEventTranslator.normalize(null)).isEmpty();
    }
}
