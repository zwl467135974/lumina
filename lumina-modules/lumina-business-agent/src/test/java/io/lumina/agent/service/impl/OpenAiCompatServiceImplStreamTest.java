package io.lumina.agent.service.impl;

import io.lumina.agent.api.dto.openai.ChatCompletionChunk;
import io.lumina.agent.api.dto.openai.ChatCompletionRequest;
import io.lumina.agent.infrastructure.mapper.AgentMapper;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.model.StreamEventType;
import io.lumina.agent.service.AgentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

/**
 * OpenAiCompatServiceImpl 流式事件映射单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class OpenAiCompatServiceImplStreamTest {

    @Mock
    private AgentService agentService;

    @Mock
    private AgentMapper agentMapper;

    private OpenAiCompatServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new OpenAiCompatServiceImpl(agentService, agentMapper);
    }

    private ChatCompletionRequest request(String userContent) {
        ChatCompletionRequest.Message message = new ChatCompletionRequest.Message();
        message.setRole("user");
        message.setContent(userContent);
        ChatCompletionRequest request = new ChatCompletionRequest();
        request.setModel("agent-1");
        request.setStream(true);
        request.setMessages(List.of(message));
        return request;
    }

    @Test
    void streamMapsReasoningActingFinalAndDropsToolResult() {
        when(agentService.executeAgentStream(eq(1L), eq("hi"), isNull()))
                .thenReturn(Flux.just(
                        new StreamChunk(StreamEventType.REASONING_CHUNK, "想想", false),
                        new StreamChunk(StreamEventType.ACTING_CHUNK, "▶ 子任务", false),
                        new StreamChunk(StreamEventType.TOOL_RESULT, "工具输出", false),
                        new StreamChunk(StreamEventType.FINAL, "答案", true)));

        List<ChatCompletionChunk> chunks = service.executeStream(request("hi")).collectList().block();

        assertThat(chunks).isNotNull();
        // 4 个输入分片 → 3 个内容分片 + 1 个终止分片（TOOL_RESULT 不映射）
        assertThat(chunks).hasSize(4);

        ChatCompletionChunk first = chunks.get(0);
        assertThat(first.getChoices().get(0).getDelta().getReasoningContent()).isEqualTo("想想");
        assertThat(first.getChoices().get(0).getDelta().getRole()).isEqualTo("assistant");

        ChatCompletionChunk second = chunks.get(1);
        assertThat(second.getChoices().get(0).getDelta().getReasoningContent()).isEqualTo("▶ 子任务");
        assertThat(second.getChoices().get(0).getDelta().getRole()).isNull();

        ChatCompletionChunk third = chunks.get(2);
        assertThat(third.getChoices().get(0).getDelta().getContent()).isEqualTo("答案");
        assertThat(third.getChoices().get(0).getDelta().getRole()).isNull();

        ChatCompletionChunk stop = chunks.get(3);
        assertThat(stop.getChoices().get(0).getFinishReason()).isEqualTo("stop");
        assertThat(stop.getChoices().get(0).getDelta().getContent()).isNull();

        // 工具输出绝不能落进 OpenAI 响应的 content
        assertThat(chunks).noneMatch(c -> "工具输出".equals(c.getChoices().get(0).getDelta().getContent()));
    }

    @Test
    void streamDropsTextDeltasAndToolLifecycleSoContentStaysTheFinalAnswer() {
        when(agentService.executeAgentStream(eq(1L), eq("hi"), isNull()))
                .thenReturn(Flux.just(
                        new StreamChunk(StreamEventType.REASONING_CHUNK, "先想想", false),
                        new StreamChunk(StreamEventType.TEXT_CHUNK, "让我", false),
                        new StreamChunk(StreamEventType.TEXT_CHUNK, "查一下。", false),
                        new StreamChunk(StreamEventType.TOOL_CALL_START,
                                "{\"toolCallId\":\"call-1\",\"toolCallName\":\"getCurrentTime\"}", false),
                        new StreamChunk(StreamEventType.TOOL_CALL_ARGS, "{\"toolCallId\":\"call-1\",\"delta\":\"{}\"}", false),
                        new StreamChunk(StreamEventType.TOOL_CALL_END, "{\"toolCallId\":\"call-1\"}", false),
                        new StreamChunk(StreamEventType.TOOL_RESULT_CHUNK, "{\"toolCallId\":\"call-1\",\"delta\":\"09\"}", false),
                        new StreamChunk(StreamEventType.TOOL_RESULT,
                                "{\"toolCallId\":\"call-1\",\"content\":\"09:38\"}", false),
                        new StreamChunk(StreamEventType.TEXT_CHUNK, "现在", false),
                        new StreamChunk(StreamEventType.TEXT_CHUNK, " 09:38。", false),
                        new StreamChunk(StreamEventType.FINAL, "现在 09:38。", true)));

        List<ChatCompletionChunk> chunks = service.executeStream(request("hi")).collectList().block();

        assertThat(chunks).isNotNull();
        // 正文增量与工具生命周期不下发：只有思考 → 终态正文 → 终止，content 与非流式响应一致
        assertThat(chunks).hasSize(3);
        assertThat(chunks.get(0).getChoices().get(0).getDelta().getReasoningContent()).isEqualTo("先想想");
        assertThat(chunks.get(1).getChoices().get(0).getDelta().getContent()).isEqualTo("现在 09:38。");
        assertThat(chunks.get(2).getChoices().get(0).getFinishReason()).isEqualTo("stop");
        assertThat(chunks).allSatisfy(c -> {
            String content = c.getChoices().get(0).getDelta().getContent();
            String reasoning = c.getChoices().get(0).getDelta().getReasoningContent();
            assertThat(content == null || content.equals("现在 09:38。")).isTrue();
            assertThat(reasoning == null || reasoning.equals("先想想")).isTrue();
        });
    }

    @Test
    void streamMapsErrorChunkIntoPrefixedContent() {
        when(agentService.executeAgentStream(eq(1L), eq("hi"), isNull()))
                .thenReturn(Flux.just(
                        new StreamChunk(StreamEventType.FINAL, "前半", true),
                        new StreamChunk(StreamEventType.ERROR, "超时", true)));

        List<ChatCompletionChunk> chunks = service.executeStream(request("hi")).collectList().block();

        assertThat(chunks).isNotNull();
        assertThat(chunks).hasSize(3);
        assertThat(chunks.get(0).getChoices().get(0).getDelta().getContent()).isEqualTo("前半");
        assertThat(chunks.get(1).getChoices().get(0).getDelta().getContent()).isEqualTo("[ERROR] 超时");
        assertThat(chunks.get(2).getChoices().get(0).getFinishReason()).isEqualTo("stop");
    }
}
