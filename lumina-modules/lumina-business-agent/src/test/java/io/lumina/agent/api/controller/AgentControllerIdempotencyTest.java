package io.lumina.agent.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.api.dto.AgentTaskRequestDTO;
import io.lumina.agent.api.dto.MultimodalRequestDTO;
import io.lumina.agent.infrastructure.entity.AgentTaskDO;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.AgentTaskBatchService;
import io.lumina.agent.service.AgentTaskService;
import io.lumina.agent.service.AgentTemplateService;
import io.lumina.agent.service.ConversationService;
import io.lumina.agent.service.IdempotencyGuard;
import io.lumina.agent.service.KnowledgeBaseService;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AgentController 执行幂等护栏测试
 *
 * <p>六个执行入口（同步、多模态、流式、多模态流式、对话、异步提交）都必须先取得幂等键再执行；
 * 重复的请求在触达 Agent / 会话服务之前就被拒绝。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class AgentControllerIdempotencyTest {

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

    private MultimodalRequestDTO multimodal(String task) {
        MultimodalRequestDTO dto = new MultimodalRequestDTO();
        dto.setTask(task);
        dto.setFileUuids(List.of());
        return dto;
    }

    @Test
    void syncExecuteTakesTheKeyBeforeExecuting() {
        when(agentService.executeAgentForResult(1L, "task", null, "BUILD")).thenReturn(ExecuteResult.success("ok"));

        controller.executeAgent(1L, Map.of("task", "task"), "req-1");

        InOrder inOrder = inOrder(idempotencyGuard, agentService);
        inOrder.verify(idempotencyGuard).acquireOrThrow("agent:execute", "req-1");
        inOrder.verify(agentService).executeAgentForResult(1L, "task", null, "BUILD");
    }

    @Test
    void aDuplicateSyncExecuteNeverReachesTheAgent() {
        doThrow(new BusinessException(ErrorCode.DUPLICATE_REQUEST))
                .when(idempotencyGuard).acquireOrThrow("agent:execute", "req-1");

        assertThatThrownBy(() -> controller.executeAgent(1L, Map.of("task", "task"), "req-1"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.DUPLICATE_REQUEST);
        verifyNoInteractions(agentService);
    }

    @Test
    void streamExecuteTakesTheKeyBeforeSubscribingToTheAgentStream() {
        when(agentService.executeAgentStream(1L, "task", null, "BUILD")).thenReturn(Flux.empty());

        controller.executeAgentStream(1L, "task", null, null, "req-s");

        InOrder inOrder = inOrder(idempotencyGuard, agentService);
        inOrder.verify(idempotencyGuard).acquireOrThrow("agent:execute", "req-s");
        inOrder.verify(agentService).executeAgentStream(1L, "task", null, "BUILD");
    }

    @Test
    void multimodalExecuteTakesTheKey() {
        when(agentService.executeAgentMultimodalForResult(eq(1L), eq("task"), anyList(), eq(null), eq("BUILD")))
                .thenReturn(ExecuteResult.success("ok"));

        controller.executeAgentMultimodal(1L, multimodal("task"), "req-m");

        InOrder inOrder = inOrder(idempotencyGuard, agentService);
        inOrder.verify(idempotencyGuard).acquireOrThrow("agent:execute", "req-m");
        inOrder.verify(agentService).executeAgentMultimodalForResult(eq(1L), eq("task"), anyList(), eq(null), eq("BUILD"));
    }

    @Test
    void multimodalStreamTakesTheKeyBeforeSubscribing() {
        when(agentService.executeAgentMultimodalStream(eq(1L), eq("task"), anyList(), eq(null), eq("BUILD")))
                .thenReturn(Flux.empty());

        controller.executeAgentMultimodalStream(1L, multimodal("task"), "req-ms");

        InOrder inOrder = inOrder(idempotencyGuard, agentService);
        inOrder.verify(idempotencyGuard).acquireOrThrow("agent:execute", "req-ms");
        inOrder.verify(agentService).executeAgentMultimodalStream(eq(1L), eq("task"), anyList(), eq(null), eq("BUILD"));
    }

    @Test
    void chatTakesItsOwnScopeBeforeCreatingTheConversation() {
        when(conversationService.createConversation(1L, null))
                .thenReturn(conversation("conv-1"));
        when(agentService.executeAgentForResult(1L, "hi", "conv-1", "BUILD")).thenReturn(ExecuteResult.success("reply"));

        Map<String, String> data = controller.chat(1L, Map.of("message", "hi"), "req-c").getData();

        assertThat(data).containsEntry("conversationId", "conv-1").containsEntry("reply", "reply");
        InOrder inOrder = inOrder(idempotencyGuard, conversationService);
        inOrder.verify(idempotencyGuard).acquireOrThrow("agent:chat", "req-c");
        inOrder.verify(conversationService).createConversation(1L, null);
    }

    @Test
    void aDuplicateChatDoesNotCreateAnotherConversation() {
        doThrow(new BusinessException(ErrorCode.DUPLICATE_REQUEST))
                .when(idempotencyGuard).acquireOrThrow("agent:chat", "req-c");

        assertThatThrownBy(() -> controller.chat(1L, Map.of("message", "hi"), "req-c"))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(conversationService, agentService);
    }

    @Test
    void asyncSubmitUsesItsOwnScope() {
        when(agentTaskService.submitTask(eq(1L), any(AgentTaskRequestDTO.class))).thenReturn(new AgentTaskDO());
        AgentTaskRequestDTO dto = new AgentTaskRequestDTO();
        dto.setTask("t");

        controller.submitAgentTask(1L, dto, "req-a");

        InOrder inOrder = inOrder(idempotencyGuard, agentTaskService);
        inOrder.verify(idempotencyGuard).acquireOrThrow("agent:execute:async", "req-a");
        inOrder.verify(agentTaskService).submitTask(eq(1L), any(AgentTaskRequestDTO.class));
    }

    @Test
    void anEmptyTaskIsRejectedBeforeTheKeyIsConsumed() {
        assertThatThrownBy(() -> controller.executeAgent(1L, Map.of("task", "  "), "req-1"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.AGENT_TASK_EMPTY);
        verifyNoInteractions(idempotencyGuard);

        assertThatThrownBy(() -> controller.chat(1L, Map.of("message", ""), "req-2"))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(idempotencyGuard);
    }

    private static io.lumina.agent.infrastructure.entity.ConversationDO conversation(String uuid) {
        io.lumina.agent.infrastructure.entity.ConversationDO conv = new io.lumina.agent.infrastructure.entity.ConversationDO();
        conv.setConversationUuid(uuid);
        return conv;
    }
}
