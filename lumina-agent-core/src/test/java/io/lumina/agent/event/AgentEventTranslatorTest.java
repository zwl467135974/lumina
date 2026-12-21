package io.lumina.agent.event;

import io.agentscope.core.agent.Event;
import io.agentscope.core.agent.EventType;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.model.ChatUsage;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.StreamChunk;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AgentEventTranslator / StreamChunkProjector 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class AgentEventTranslatorTest {

    private static StreamChunk projectFirst(Event event) {
        return AgentEventTranslator.translate(event).stream()
                .map(StreamChunkProjector::project)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    @Test
    void agentResultTranslatesToTextMessageContentWithTokenUsage() {
        Msg msg = Msg.builder().role(MsgRole.ASSISTANT).textContent("最终回答")
                .usage(ChatUsage.builder().inputTokens(11).outputTokens(22).build())
                .build();
        Event event = new Event(EventType.AGENT_RESULT, msg, true);

        List<AgentEvent> events = AgentEventTranslator.translate(event);

        assertThat(events).hasSize(1);
        AgentEvent.TextMessageContent content = (AgentEvent.TextMessageContent) events.get(0);
        assertThat(content.delta()).isEqualTo("最终回答");
        assertThat(content.last()).isTrue();
        assertThat(content.tokenUsage()).isNotNull();
        assertThat(content.tokenUsage().getPromptTokens()).isEqualTo(11);
        assertThat(content.tokenUsage().getCompletionTokens()).isEqualTo(22);

        StreamChunk chunk = StreamChunkProjector.project(content);
        assertThat(chunk.type()).isEqualTo("FINAL");
        assertThat(chunk.content()).isEqualTo("最终回答");
        assertThat(chunk.last()).isTrue();
        assertThat(chunk.tokenUsage().getPromptTokens()).isEqualTo(11L);
    }

    @Test
    void reasoningChunkTranslatesToReasoningMessageContent() {
        Msg msg = Msg.builder().role(MsgRole.ASSISTANT).textContent("思考中").build();
        Event event = new Event(EventType.REASONING, msg, false);

        List<AgentEvent> events = AgentEventTranslator.translate(event);

        assertThat(events).hasSize(1);
        assertThat(events.get(0).type()).isEqualTo("REASONING_MESSAGE_CONTENT");
        StreamChunk chunk = StreamChunkProjector.project(events.get(0));
        assertThat(chunk.type()).isEqualTo("REASONING_CHUNK");
        assertThat(chunk.content()).isEqualTo("思考中");
        assertThat(chunk.last()).isFalse();
    }

    @Test
    void finalReasoningEventClosesReasoningPhase() {
        Msg msg = Msg.builder().role(MsgRole.ASSISTANT).textContent("思考完成").build();
        Event event = new Event(EventType.REASONING, msg, true);

        List<AgentEvent> events = AgentEventTranslator.translate(event);

        assertThat(events).extracting(AgentEvent::type)
                .containsExactly("REASONING_MESSAGE_CONTENT", "REASONING_MESSAGE_END", "REASONING_END");
        // 只有内容事件投影到旧协议分片
        long chunkCount = events.stream().map(StreamChunkProjector::project).filter(Objects::nonNull).count();
        assertThat(chunkCount).isEqualTo(1);
    }

    @Test
    void toolResultTranslatesToStructuredToolEventsAndProjectsToolResultText() {
        Msg msg = Msg.builder().role(MsgRole.TOOL)
                .content(List.of(new ToolResultBlock("call-1", "http_request",
                        TextBlock.builder().text("{\"status\":200}").build())))
                .build();
        Event event = new Event(EventType.TOOL_RESULT, msg, false);

        List<AgentEvent> events = AgentEventTranslator.translate(event);

        assertThat(events).extracting(AgentEvent::type)
                .containsExactly("TOOL_CALL_START", "TOOL_CALL_END", "TOOL_CALL_RESULT");
        AgentEvent.ToolCallStart start = (AgentEvent.ToolCallStart) events.get(0);
        assertThat(start.toolCallId()).isEqualTo("call-1");
        assertThat(start.toolCallName()).isEqualTo("http_request");
        AgentEvent.ToolCallResult result = (AgentEvent.ToolCallResult) events.get(2);
        assertThat(result.toolCallId()).isEqualTo("call-1");
        assertThat(result.content()).isEqualTo("{\"status\":200}");
        assertThat(result.role()).isEqualTo("tool");

        StreamChunk chunk = StreamChunkProjector.project(result);
        assertThat(chunk.type()).isEqualTo("TOOL_RESULT");
        assertThat(chunk.content()).isEqualTo("{\"status\":200}");
    }

    @Test
    void toolResultWithoutBlocksFallsBackToCustomEvent() {
        Msg msg = Msg.builder().role(MsgRole.TOOL).textContent("纯文本结果").build();
        Event event = new Event(EventType.TOOL_RESULT, msg, false);

        List<AgentEvent> events = AgentEventTranslator.translate(event);

        assertThat(events).hasSize(1);
        assertThat(events.get(0).type()).isEqualTo("CUSTOM");
        StreamChunk chunk = StreamChunkProjector.project(events.get(0));
        assertThat(chunk.type()).isEqualTo("TOOL_RESULT");
        assertThat(chunk.content()).isEqualTo("纯文本结果");
    }

    @Test
    void summaryAndHintTranslateToCustomEvents() {
        Msg msg = Msg.builder().role(MsgRole.ASSISTANT).textContent("摘要").build();

        StreamChunk summary = projectFirst(new Event(EventType.SUMMARY, msg, false));
        StreamChunk hint = projectFirst(new Event(EventType.HINT, msg, false));

        assertThat(summary.type()).isEqualTo("SUMMARY");
        assertThat(summary.content()).isEqualTo("摘要");
        assertThat(hint.type()).isEqualTo("HINT");
    }

    @Test
    void nullTypeFallsBackToChunkCustomEvent() {
        Msg msg = Msg.builder().role(MsgRole.ASSISTANT).textContent("内容").build();

        StreamChunk chunk = projectFirst(new Event(null, msg, false));

        assertThat(chunk.type()).isEqualTo("CHUNK");
        assertThat(chunk.content()).isEqualTo("内容");
    }

    @Test
    void nullEventTranslatesToEmptyList() {
        assertThat(AgentEventTranslator.translate(null)).isEmpty();
    }

    @Test
    void boundaryEventsDoNotProjectToLegacyChunks() {
        AgentEvent toolStart = new AgentEvent.ToolCallStart("c1", "tool");
        AgentEvent toolEnd = new AgentEvent.ToolCallEnd("c1");
        AgentEvent reasoningEnd = new AgentEvent.ReasoningEnd("m1");
        AgentEvent runStarted = new AgentEvent.RunStarted("t", "r");

        assertThat(StreamChunkProjector.project(toolStart)).isNull();
        assertThat(StreamChunkProjector.project(toolEnd)).isNull();
        assertThat(StreamChunkProjector.project(reasoningEnd)).isNull();
        assertThat(StreamChunkProjector.project(runStarted)).isNull();
    }

    @Test
    void tokenUsageExtractionReturnsNullForPlainMessage() {
        Msg msg = Msg.builder().role(MsgRole.ASSISTANT).textContent("x").build();
        ExecuteResult.TokenUsage usage = AgentEventTranslator.extractTokenUsage(msg);
        assertThat(usage).isNull();
    }
}
