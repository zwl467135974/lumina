package io.lumina.agent.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.api.dto.MultimodalRequestDTO;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.model.StreamChunk;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.AgentTaskBatchService;
import io.lumina.agent.service.AgentTaskService;
import io.lumina.agent.service.AgentTemplateService;
import io.lumina.agent.service.ConversationService;
import io.lumina.agent.service.IdempotencyGuard;
import io.lumina.agent.service.KnowledgeBaseService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 控制台执行端点的默认会话模式（B1 批次 4）
 *
 * <p>设计 4.7：控制台的同步 / 多模态 / 流式 / 多模态流式 / 对话端点在未指定 sessionMode 时
 * 默认 BUILD（非只读工具需要确认），显式传入的值原样交给服务层归一化；
 * 异步任务端点不涉及会话模式，保持非交互语义。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class AgentControllerConsoleModeTest {

    @InjectMocks
    private AgentController controller;

    @Mock
    private AgentService agentService;

    @Mock
    private AgentTaskService agentTaskService;

    @Mock
    private AgentTaskBatchService agentTaskBatchService;

    @Mock
    private AgentTemplateService agentTemplateService;

    @Mock
    private ConversationService conversationService;

    @Mock
    private ObjectMapper objectMapper;

    @Mock
    private KnowledgeBaseService knowledgeBaseService;

    @Mock
    private IdempotencyGuard idempotencyGuard;

    private static final String CONV = "conv-1";

    private MultimodalRequestDTO multimodal(String task, String sessionMode) {
        MultimodalRequestDTO dto = new MultimodalRequestDTO();
        dto.setTask(task);
        dto.setFileUuids(List.of());
        dto.setConversationId(CONV);
        dto.setSessionMode(sessionMode);
        return dto;
    }

    @Test
    void consoleSessionModeDefaultsOnlyWhenBlank() {
        assertThat(AgentController.consoleSessionMode(null)).isEqualTo("BUILD");
        assertThat(AgentController.consoleSessionMode("   ")).isEqualTo("BUILD");
        assertThat(AgentController.consoleSessionMode("PLAN")).isEqualTo("PLAN");
        assertThat(AgentController.consoleSessionMode("yolo")).isEqualTo("yolo");
    }

    @Test
    void syncExecuteDefaultsToBuildWhenUnspecified() {
        when(agentService.executeAgentForResult(1L, "task", CONV, "BUILD")).thenReturn(ExecuteResult.success("ok"));

        assertThat(controller.executeAgent(1L, Map.of("task", "task", "conversationId", CONV), null).getData())
                .isEqualTo("ok");
    }

    @Test
    void syncExecutePassesAnExplicitModeThroughForTheServiceToNormalize() {
        when(agentService.executeAgentForResult(1L, "task", null, "yolo")).thenReturn(ExecuteResult.success("ok"));

        controller.executeAgent(1L, Map.of("task", "task", "sessionMode", "yolo"), null);

        verify(agentService).executeAgentForResult(1L, "task", null, "yolo");
    }

    @Test
    void streamDefaultsToBuildWhenUnspecified() {
        when(agentService.executeAgentStream(1L, "task", CONV, "BUILD")).thenReturn(Flux.empty());

        assertThat(controller.executeAgentStream(1L, "task", CONV, null, null).collectList().block()).isEmpty();
    }

    @Test
    void streamTreatsABlankModeAsUnspecified() {
        when(agentService.executeAgentStream(1L, "task", null, "BUILD")).thenReturn(Flux.empty());

        controller.executeAgentStream(1L, "task", null, "  ", null);

        verify(agentService).executeAgentStream(1L, "task", null, "BUILD");
    }

    @Test
    void streamPassesAnExplicitModeThrough() {
        when(agentService.executeAgentStream(1L, "task", null, "PLAN")).thenReturn(Flux.empty());

        controller.executeAgentStream(1L, "task", null, "PLAN", null);

        verify(agentService).executeAgentStream(1L, "task", null, "PLAN");
    }

    @Test
    void multimodalDefaultsToBuildAndNoLongerDropsTheRequestedMode() {
        when(agentService.executeAgentMultimodalForResult(1L, "task", List.of(), CONV, "BUILD"))
                .thenReturn(ExecuteResult.success("ok"));
        when(agentService.executeAgentMultimodalForResult(1L, "task", List.of(), CONV, "YOLO"))
                .thenReturn(ExecuteResult.success("ok"));

        assertThat(controller.executeAgentMultimodal(1L, multimodal("task", null), null).getData()).isEqualTo("ok");
        assertThat(controller.executeAgentMultimodal(1L, multimodal("task", "YOLO"), null).getData()).isEqualTo("ok");

        verify(agentService).executeAgentMultimodalForResult(1L, "task", List.of(), CONV, "BUILD");
        verify(agentService).executeAgentMultimodalForResult(1L, "task", List.of(), CONV, "YOLO");
    }

    @Test
    void multimodalStreamDefaultsToBuildWhenUnspecified() {
        when(agentService.executeAgentMultimodalStream(eq(1L), eq("task"), anyList(), eq(CONV), eq("BUILD")))
                .thenReturn(Flux.empty());

        List<ServerSentEvent<StreamChunk>> events =
                controller.executeAgentMultimodalStream(1L, multimodal("task", null), null).collectList().block();

        assertThat(events).isEmpty();
    }

    @Test
    void chatDefaultsToBuildWhenUnspecified() {
        when(agentService.executeAgentForResult(1L, "hi", CONV, "BUILD")).thenReturn(ExecuteResult.success("reply"));

        Map<String, String> body = controller.chat(1L, Map.of("message", "hi", "conversationId", CONV), null).getData();

        assertThat(body).containsEntry("conversationId", CONV).containsEntry("reply", "reply");
    }

    @Test
    void chatPassesAnExplicitModeThrough() {
        when(agentService.executeAgentForResult(1L, "hi", CONV, "PLAN")).thenReturn(ExecuteResult.success("reply"));

        controller.chat(1L, Map.of("message", "hi", "conversationId", CONV, "sessionMode", "PLAN"), null);

        verify(agentService).executeAgentForResult(1L, "hi", CONV, "PLAN");
    }
}
