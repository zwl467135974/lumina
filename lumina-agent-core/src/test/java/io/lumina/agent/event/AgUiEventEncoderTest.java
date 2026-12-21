package io.lumina.agent.event;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.model.ExecuteResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AgUiEventEncoder 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class AgUiEventEncoderTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private AgUiEventEncoder encoder;

    @BeforeEach
    void setUp() {
        encoder = new AgUiEventEncoder(objectMapper);
    }

    private List<JsonNode> parse(List<String> payloads) {
        return payloads.stream().map(json -> {
            try {
                return objectMapper.readTree(json);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).toList();
    }

    private List<String> types(List<String> payloads) {
        return parse(payloads).stream().map(node -> node.path("type").asText()).toList();
    }

    @Test
    void minimalTextSequenceIsLegal() {
        List<String> payloads = new ArrayList<>();
        payloads.addAll(encoder.start("thread-1", "run-1"));
        payloads.addAll(encoder.encodeAll(new AgentEvent.TextMessageContent("assistant", "你好", true, null)));
        payloads.addAll(encoder.encodeAll(new AgentEvent.TextMessageContent("assistant", "，世界", true,
                tokenUsage())));
        payloads.addAll(encoder.finish("thread-1", "run-1"));

        List<JsonNode> nodes = parse(payloads);
        assertThat(types(payloads)).containsExactly(
                "RUN_STARTED", "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_CONTENT",
                "TEXT_MESSAGE_END", "RUN_FINISHED");

        JsonNode started = nodes.get(0);
        assertThat(started.path("threadId").asText()).isEqualTo("thread-1");
        assertThat(started.path("runId").asText()).isEqualTo("run-1");

        String messageId = nodes.get(1).path("messageId").asText();
        assertThat(messageId).isNotBlank();
        assertThat(nodes.get(1).path("role").asText()).isEqualTo("assistant");
        assertThat(nodes.get(2).path("messageId").asText()).isEqualTo(messageId);
        assertThat(nodes.get(2).path("delta").asText()).isEqualTo("你好");
        assertThat(nodes.get(3).path("messageId").asText()).isEqualTo(messageId);
        assertThat(nodes.get(4).path("messageId").asText()).isEqualTo(messageId);

        JsonNode finished = nodes.get(5);
        assertThat(finished.path("threadId").asText()).isEqualTo("thread-1");
        assertThat(finished.path("runId").asText()).isEqualTo("run-1");

        // 旧协议提示字段（last/tokenUsage）不得出现在 AG-UI 线格式里
        assertThat(payloads.get(2)).doesNotContain("\"last\"").doesNotContain("tokenUsage");
        assertThat(payloads.get(3)).doesNotContain("\"last\"").doesNotContain("tokenUsage");
    }

    @Test
    void reasoningSequenceIsLegalAndClosedBeforeText() {
        List<String> payloads = new ArrayList<>();
        payloads.addAll(encoder.start("t", "r"));
        payloads.addAll(encoder.encodeAll(new AgentEvent.ReasoningMessageContent("assistant", "先想一下")));
        payloads.addAll(encoder.encodeAll(new AgentEvent.ReasoningMessageEnd("assistant")));
        payloads.addAll(encoder.encodeAll(new AgentEvent.ReasoningEnd("assistant")));
        payloads.addAll(encoder.encodeAll(new AgentEvent.TextMessageContent("assistant", "答案")));
        payloads.addAll(encoder.finish("t", "r"));

        assertThat(types(payloads)).containsExactly(
                "RUN_STARTED",
                "REASONING_START", "REASONING_MESSAGE_START", "REASONING_MESSAGE_CONTENT",
                "REASONING_MESSAGE_END", "REASONING_END",
                "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT",
                "TEXT_MESSAGE_END", "RUN_FINISHED");

        List<JsonNode> nodes = parse(payloads);
        String reasoningId = nodes.get(1).path("messageId").asText();
        assertThat(nodes.get(2).path("role").asText()).isEqualTo("reasoning");
        assertThat(nodes.get(3).path("messageId").asText()).isEqualTo(reasoningId);
        assertThat(nodes.get(4).path("messageId").asText()).isEqualTo(reasoningId);
        assertThat(nodes.get(5).path("messageId").asText()).isEqualTo(reasoningId);
        String textId = nodes.get(6).path("messageId").asText();
        assertThat(textId).isNotEqualTo(reasoningId);
    }

    @Test
    void textAfterOpenReasoningClosesReasoningFirst() {
        List<String> payloads = new ArrayList<>();
        payloads.addAll(encoder.start("t", "r"));
        payloads.addAll(encoder.encodeAll(new AgentEvent.ReasoningMessageContent("assistant", "想想")));
        payloads.addAll(encoder.encodeAll(new AgentEvent.TextMessageContent("assistant", "答")));
        payloads.addAll(encoder.finish("t", "r"));

        assertThat(types(payloads)).containsExactly(
                "RUN_STARTED",
                "REASONING_START", "REASONING_MESSAGE_START", "REASONING_MESSAGE_CONTENT",
                "REASONING_MESSAGE_END", "REASONING_END",
                "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT",
                "TEXT_MESSAGE_END", "RUN_FINISHED");
    }

    @Test
    void recurringSourceMessageIdGetsFreshOutputMessageId() {
        List<String> payloads = new ArrayList<>();
        payloads.addAll(encoder.start("t", "r"));
        payloads.addAll(encoder.encodeAll(new AgentEvent.TextMessageContent("assistant", "第一段", true, null)));
        payloads.addAll(encoder.encodeAll(new AgentEvent.TextMessageEnd("assistant")));
        payloads.addAll(encoder.encodeAll(new AgentEvent.TextMessageContent("assistant", "第二段", true, null)));
        payloads.addAll(encoder.finish("t", "r"));

        List<JsonNode> nodes = parse(payloads);
        assertThat(types(payloads)).containsExactly(
                "RUN_STARTED",
                "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END",
                "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END",
                "RUN_FINISHED");
        String firstId = nodes.get(1).path("messageId").asText();
        String secondId = nodes.get(4).path("messageId").asText();
        assertThat(firstId).isNotEqualTo(secondId);
    }

    @Test
    void errorClosesOpenMessageAndOmitsRunFinished() {
        List<String> payloads = new ArrayList<>();
        payloads.addAll(encoder.start("t", "r"));
        payloads.addAll(encoder.encodeAll(new AgentEvent.TextMessageContent("assistant", "部分输出")));
        payloads.addAll(encoder.error("模型超时", "EXECUTION_ERROR"));

        assertThat(types(payloads)).containsExactly(
                "RUN_STARTED", "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END", "RUN_ERROR");
        JsonNode error = parse(payloads).get(4);
        assertThat(error.path("message").asText()).isEqualTo("模型超时");
        assertThat(error.path("code").asText()).isEqualTo("EXECUTION_ERROR");
    }

    @Test
    void toolCallEventsPassThroughWithFields() {
        List<String> payloads = new ArrayList<>();
        payloads.addAll(encoder.start("t", "r"));
        payloads.addAll(encoder.encodeAll(new AgentEvent.ToolCallStart("call-1", "http_request")));
        payloads.addAll(encoder.encodeAll(new AgentEvent.ToolCallArgs("call-1", "{\"url\":\"x\"}")));
        payloads.addAll(encoder.encodeAll(new AgentEvent.ToolCallEnd("call-1")));
        payloads.addAll(encoder.encodeAll(new AgentEvent.ToolCallResult("m-1", "call-1", "ok")));
        payloads.addAll(encoder.finish("t", "r"));

        assertThat(types(payloads)).containsExactly(
                "RUN_STARTED", "TOOL_CALL_START", "TOOL_CALL_ARGS", "TOOL_CALL_END", "TOOL_CALL_RESULT",
                "RUN_FINISHED");
        List<JsonNode> nodes = parse(payloads);
        assertThat(nodes.get(1).path("toolCallId").asText()).isEqualTo("call-1");
        assertThat(nodes.get(1).path("toolCallName").asText()).isEqualTo("http_request");
        assertThat(nodes.get(2).path("delta").asText()).isEqualTo("{\"url\":\"x\"}");
        assertThat(nodes.get(4).path("toolCallId").asText()).isEqualTo("call-1");
        assertThat(nodes.get(4).path("content").asText()).isEqualTo("ok");
        assertThat(nodes.get(4).path("role").asText()).isEqualTo("tool");
    }

    @Test
    void customEventEncodesNameAndValue() {
        List<String> payloads = encoder.encodeAll(new AgentEvent.Custom("RAG_SOURCES", "[{\"docId\":\"d1\"}]", false));

        assertThat(payloads).hasSize(1);
        JsonNode node = parse(payloads).get(0);
        assertThat(node.path("type").asText()).isEqualTo("CUSTOM");
        assertThat(node.path("name").asText()).isEqualTo("RAG_SOURCES");
        assertThat(node.path("value").asText()).isEqualTo("[{\"docId\":\"d1\"}]");
    }

    @Test
    void emptyDeltaDoesNotOpenAMessage() {
        List<String> payloads = new ArrayList<>();
        payloads.addAll(encoder.encodeAll(new AgentEvent.TextMessageContent("assistant", "")));
        payloads.addAll(encoder.encodeAll(new AgentEvent.ReasoningMessageContent("assistant", null)));
        payloads.addAll(encoder.finish("t", "r"));

        assertThat(types(payloads)).containsExactly("RUN_FINISHED");
    }

    @Test
    void streamChunkEventMapperMapsLuminaTypes() {
        List<AgentEvent> finalEvents = StreamChunkEventMapper.fromChunk(
                new io.lumina.agent.model.StreamChunk("FINAL", "答", true), "assistant");
        assertThat(finalEvents).hasSize(1);
        assertThat(finalEvents.get(0).type()).isEqualTo("TEXT_MESSAGE_CONTENT");

        List<AgentEvent> reasoningEvents = StreamChunkEventMapper.fromChunk(
                new io.lumina.agent.model.StreamChunk("REASONING_CHUNK", "想", false), "assistant");
        assertThat(reasoningEvents.get(0).type()).isEqualTo("REASONING_MESSAGE_CONTENT");

        List<AgentEvent> actingEvents = StreamChunkEventMapper.fromChunk(
                new io.lumina.agent.model.StreamChunk("ACTING_CHUNK", "▶ 子任务", false), "assistant");
        assertThat(actingEvents.get(0).type()).isEqualTo("CUSTOM");

        List<AgentEvent> errorEvents = StreamChunkEventMapper.fromChunk(
                new io.lumina.agent.model.StreamChunk("ERROR", "失败", true), "assistant");
        assertThat(errorEvents.get(0).type()).isEqualTo("RUN_ERROR");
    }

    private ExecuteResult.TokenUsage tokenUsage() {
        ExecuteResult.TokenUsage usage = new ExecuteResult.TokenUsage();
        usage.setPromptTokens(1);
        usage.setCompletionTokens(2);
        usage.setTotalTokens(3);
        return usage;
    }
}
