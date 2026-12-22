package io.lumina.agent.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.api.dto.AgUiRunRequest;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.agent.service.AgentService;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AgUiServiceImpl 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class AgUiServiceImplTest {

    @Mock
    private AgentService agentService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private AgUiServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AgUiServiceImpl(agentService, objectMapper);
    }

    private AgUiRunRequest request(String threadId, String runId, AgUiRunRequest.Message... messages) {
        AgUiRunRequest request = new AgUiRunRequest();
        request.setThreadId(threadId);
        request.setRunId(runId);
        request.setMessages(List.of(messages));
        return request;
    }

    private AgUiRunRequest.Message message(String role, String content) {
        AgUiRunRequest.Message message = new AgUiRunRequest.Message();
        message.setRole(role);
        message.setContent(content);
        return message;
    }

    private List<String> types(List<String> payloads) {
        return payloads.stream().map(this::readTree).map(node -> node.path("type").asText()).toList();
    }

    private JsonNode readTree(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void runEmitsLegalAgUiSequence() {
        when(agentService.executeAgentStream(eq(1L), eq("你好"), isNull(), isNull()))
                .thenReturn(Flux.just(
                        new StreamChunk(StreamEventType.REASONING_CHUNK, "思考", false),
                        new StreamChunk(StreamEventType.TOOL_RESULT, "工具输出", false),
                        new StreamChunk(StreamEventType.FINAL, "回答", true)));

        List<String> payloads = service.run(1L,
                request("thread-1", "run-1", message("user", "你好"))).collectList().block();

        assertThat(payloads).isNotNull();
        assertThat(types(payloads)).containsExactly(
                "RUN_STARTED",
                "REASONING_START", "REASONING_MESSAGE_START", "REASONING_MESSAGE_CONTENT",
                "REASONING_MESSAGE_END", "REASONING_END",
                "TOOL_CALL_RESULT",
                "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END",
                "RUN_FINISHED");
        JsonNode started = readTree(payloads.get(0));
        assertThat(started.path("threadId").asText()).isEqualTo("thread-1");
        assertThat(started.path("runId").asText()).isEqualTo("run-1");
        // 纯文本 TOOL_RESULT（无 JSON 载荷）也能还原为 TOOL_CALL_RESULT，工具调用 ID 由映射器兜底生成
        JsonNode result = readTree(payloads.get(6));
        assertThat(result.path("content").asText()).isEqualTo("工具输出");
        assertThat(result.path("toolCallId").asText()).startsWith("call-");
        JsonNode finished = readTree(payloads.get(payloads.size() - 1));
        assertThat(finished.path("threadId").asText()).isEqualTo("thread-1");
        assertThat(finished.path("runId").asText()).isEqualTo("run-1");
    }

    @Test
    void runEmitsTypedToolLifecycleAndDoesNotRepeatFinalText() {
        // 真实模型的典型分片序列：过程叙述 → 工具调用生命周期 → 最终回答增量 → 终态全文（与增量重复）
        when(agentService.executeAgentStream(eq(1L), eq("hi"), isNull(), isNull()))
                .thenReturn(Flux.just(
                        new StreamChunk(StreamEventType.TEXT_CHUNK, "让我查一下时间。", false),
                        new StreamChunk(StreamEventType.TOOL_CALL_START,
                                "{\"toolCallId\":\"call-1\",\"toolCallName\":\"getCurrentTime\"}", false),
                        new StreamChunk(StreamEventType.TOOL_CALL_ARGS, "{\"toolCallId\":\"call-1\",\"delta\":\"{}\"}", false),
                        new StreamChunk(StreamEventType.TOOL_CALL_END, "{\"toolCallId\":\"call-1\"}", false),
                        new StreamChunk(StreamEventType.TOOL_RESULT_CHUNK, "{\"toolCallId\":\"call-1\",\"delta\":\"09\"}", false),
                        new StreamChunk(StreamEventType.TOOL_RESULT,
                                "{\"toolCallId\":\"call-1\",\"content\":\"09:38\"}", false),
                        new StreamChunk(StreamEventType.TEXT_CHUNK, "现在", false),
                        new StreamChunk(StreamEventType.TEXT_CHUNK, " 09:38。", false),
                        new StreamChunk(StreamEventType.FINAL, "现在 09:38。", true, tokenUsage())));

        List<String> payloads = service.run(1L, request("thread-1", "run-1", message("user", "hi")))
                .collectList().block();

        assertThat(payloads).isNotNull();
        assertThat(types(payloads)).containsExactly(
                "RUN_STARTED",
                "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END",
                "TOOL_CALL_START", "TOOL_CALL_ARGS", "TOOL_CALL_END", "TOOL_CALL_RESULT",
                "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_CONTENT",
                "TEXT_MESSAGE_END",
                "RUN_FINISHED");
        JsonNode call = readTree(payloads.get(4));
        assertThat(call.path("toolCallId").asText()).isEqualTo("call-1");
        assertThat(call.path("toolCallName").asText()).isEqualTo("getCurrentTime");
        assertThat(readTree(payloads.get(7)).path("content").asText()).isEqualTo("09:38");
        String narrationId = readTree(payloads.get(1)).path("messageId").asText();
        String answerId = readTree(payloads.get(8)).path("messageId").asText();
        assertThat(narrationId).isNotEqualTo(answerId);
        // 最终回答只输出一次（终态不重复）
        assertThat(payloads.stream().map(this::readTree)
                .filter(n -> "TEXT_MESSAGE_CONTENT".equals(n.path("type").asText())
                        && answerId.equals(n.path("messageId").asText()))
                .map(n -> n.path("delta").asText())
                .toList())
                .containsExactly("现在", " 09:38。");
    }

    private static ExecuteResult.TokenUsage tokenUsage() {
        ExecuteResult.TokenUsage usage = new ExecuteResult.TokenUsage();
        usage.setPromptTokens(1);
        usage.setCompletionTokens(2);
        usage.setTotalTokens(3);
        return usage;
    }

    @Test
    void runGeneratesThreadAndRunIdsWhenAbsent() {
        when(agentService.executeAgentStream(eq(1L), eq("hi"), isNull(), isNull()))
                .thenReturn(Flux.just(new StreamChunk(StreamEventType.FINAL, "ok", true)));

        List<String> payloads = service.run(1L, request(null, null, message("user", "hi")))
                .collectList().block();

        assertThat(payloads).isNotNull();
        JsonNode started = readTree(payloads.get(0));
        assertThat(started.path("threadId").asText()).startsWith("thread-");
        assertThat(started.path("runId").asText()).startsWith("run-");
    }

    @Test
    void runTurnsErrorChunkIntoRunErrorWithoutRunFinished() {
        when(agentService.executeAgentStream(eq(1L), eq("hi"), isNull(), isNull()))
                .thenReturn(Flux.just(
                        new StreamChunk(StreamEventType.FINAL, "部分", false),
                        new StreamChunk(StreamEventType.ERROR, "模型超时", true)));

        List<String> payloads = service.run(1L, request("t", "r", message("user", "hi")))
                .collectList().block();

        assertThat(payloads).isNotNull();
        assertThat(types(payloads)).containsExactly(
                "RUN_STARTED",
                "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END",
                "RUN_ERROR");
        JsonNode error = readTree(payloads.get(payloads.size() - 1));
        assertThat(error.path("message").asText()).isEqualTo("模型超时");
        assertThat(error.path("code").asText()).isEqualTo("EXECUTION_ERROR");
    }

    @Test
    void runTurnsStreamExceptionIntoRunError() {
        when(agentService.executeAgentStream(eq(1L), eq("hi"), isNull(), isNull()))
                .thenReturn(Flux.concat(
                        Flux.just(new StreamChunk(StreamEventType.FINAL, "部分", false)),
                        Flux.error(new IllegalStateException("连接中断"))));

        List<String> payloads = service.run(1L, request("t", "r", message("user", "hi")))
                .collectList().block();

        assertThat(payloads).isNotNull();
        assertThat(types(payloads)).containsExactly(
                "RUN_STARTED", "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END", "RUN_ERROR");
        JsonNode error = readTree(payloads.get(payloads.size() - 1));
        assertThat(error.path("message").asText()).isEqualTo("连接中断");
    }

    @Test
    void runRejectsRequestsWithoutTurns() {
        assertThatThrownBy(() -> service.run(1L, request("t", "r")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.run(1L, request("t", "r", message("system", "只给系统指令"))))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.run(1L, null))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void runComposesSystemHistoryAndCurrentTask() {
        when(agentService.executeAgentStream(eq(2L), any(String.class), isNull(), isNull()))
                .thenReturn(Flux.empty());

        service.run(2L, request("t", "r",
                message("system", "你是助手"),
                message("user", "第一问"),
                message("assistant", "第一答"),
                message("tool", "历史工具输出"),
                message("user", "第二问"))).collectList().block();

        ArgumentCaptor<String> taskCaptor = ArgumentCaptor.forClass(String.class);
        verify(agentService).executeAgentStream(eq(2L), taskCaptor.capture(), isNull(), isNull());
        assertThat(taskCaptor.getValue())
                .contains("[系统指令]")
                .contains("你是助手")
                .contains("[对话历史]")
                .contains("用户：第一问")
                .contains("助手：第一答")
                .contains("[当前任务]\n第二问")
                .doesNotContain("历史工具输出");
    }
}
