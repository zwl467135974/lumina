package io.lumina.agent.api.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.api.dto.CreateAgentDTO;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.AgentTaskBatchService;
import io.lumina.agent.service.AgentTaskResumeService;
import io.lumina.agent.service.AgentTaskService;
import io.lumina.agent.service.AgentTemplateService;
import io.lumina.agent.service.ConversationService;
import io.lumina.agent.service.IdempotencyGuard;
import io.lumina.agent.service.KnowledgeBaseService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AgentController 更新接口的回写语义
 *
 * <p>编辑表单提交回来的是整份配置：接口回显的 llmConfig 里 API Key 是脱敏后的 null、tools 是数组。
 * 固定住三条：没有重新输入 Key 就沿用已保存的 Key、重新输入了就用新 Key、
 * tools 传空数组表示恢复为全部可用工具而不传表示不改。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class AgentControllerUpdateTest {

    private static final String SAVED = "{\"modelType\":\"openai\",\"modelName\":\"glm-4-flash\","
            + "\"apiKey\":\"saved-key\",\"baseUrl\":\"https://example.invalid/v1\"}";

    @InjectMocks
    private AgentController controller;

    @Mock
    private AgentService agentService;

    @Mock
    private AgentTaskService agentTaskService;

    @Mock
    private AgentTaskResumeService agentTaskResumeService;

    @Mock
    private AgentTaskBatchService agentTaskBatchService;

    @Mock
    private AgentTemplateService agentTemplateService;

    @Mock
    private ConversationService conversationService;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private KnowledgeBaseService knowledgeBaseService;

    @Mock
    private IdempotencyGuard idempotencyGuard;

    private static CreateAgentDTO dto(List<String> tools, String apiKey) {
        CreateAgentDTO.LlmConfigDTO llmConfig = new CreateAgentDTO.LlmConfigDTO();
        llmConfig.setModelType("openai");
        llmConfig.setModelName("glm-4-flash");
        llmConfig.setApiKey(apiKey);
        CreateAgentDTO dto = new CreateAgentDTO();
        dto.setAgentName("客服");
        dto.setAgentType("ReAct");
        dto.setTools(tools);
        dto.setLlmConfig(llmConfig);
        return dto;
    }

    private Agent existing(String llmConfig, String tools) {
        Agent agent = new Agent();
        agent.setAgentId(5L);
        agent.setLlmConfig(llmConfig);
        agent.setTools(tools);
        return agent;
    }

    /** 跑一次更新，返回真正交给 Service 的 Agent（入库前的领域对象） */
    private Agent submitted(CreateAgentDTO dto, Agent existing) {
        // 不带 llmConfig 的用例不会去读已保存的配置：这个桩允许用不上
        lenient().when(agentService.getAgentById(5L)).thenReturn(existing);
        when(agentService.updateAgent(anyLong(), any(Agent.class))).thenAnswer(inv -> inv.getArgument(1));
        controller.updateAgent(5L, dto);
        ArgumentCaptor<Agent> captor = ArgumentCaptor.forClass(Agent.class);
        verify(agentService).updateAgent(anyLong(), captor.capture());
        return captor.getValue();
    }

    @Test
    void theSavedApiKeyIsKeptWhenItIsNotEnteredAgain() {
        Agent agent = submitted(dto(List.of("util.calculate"), null), existing(SAVED, "util.calculate"));

        assertThat(agent.getLlmConfig())
                .contains("\"apiKey\":\"saved-key\"")
                .contains("\"modelName\":\"glm-4-flash\"");
    }

    @Test
    void aBlankApiKeyCountsAsNotEntered() {
        Agent agent = submitted(dto(List.of("util.calculate"), "  "), existing(SAVED, "util.calculate"));

        assertThat(agent.getLlmConfig()).contains("\"apiKey\":\"saved-key\"");
    }

    @Test
    void aNewlyEnteredApiKeyReplacesTheSavedOne() {
        Agent agent = submitted(dto(List.of("util.calculate"), "new-key"), existing(SAVED, "util.calculate"));

        assertThat(agent.getLlmConfig()).contains("\"apiKey\":\"new-key\"").doesNotContain("saved-key");
    }

    @Test
    void anAgentWithoutASavedKeyKeepsTheKeyEmpty() {
        // 一直沿用全局 Key 的 Agent：补不出 Key，运行时对空 Key 回退到全局 Key
        Agent agent = submitted(dto(List.of("util.calculate"), null), existing(null, "util.calculate"));

        assertThat(agent.getLlmConfig()).contains("\"apiKey\":null");
    }

    @Test
    void omittingTheLlmConfigDoesNotTouchTheSavedOne() {
        CreateAgentDTO dto = dto(List.of("util.calculate"), null);
        dto.setLlmConfig(null);

        Agent agent = submitted(dto, existing(SAVED, "util.calculate"));

        // 交给 Service 的是 null：Service 对 null 字段跳过，已保存的配置原样保留
        assertThat(agent.getLlmConfig()).isNull();
    }

    @Test
    void anEmptyToolListClearsTheWhitelist() {
        Agent agent = submitted(dto(List.of(), null), existing(null, "util.calculate"));

        assertThat(agent.getTools()).isEmpty();
    }

    @Test
    void omittingTheToolListKeepsTheWhitelist() {
        Agent agent = submitted(dto(null, null), existing(null, "util.calculate"));

        assertThat(agent.getTools()).isNull();
    }

    @Test
    void aChosenToolListIsJoinedWithCommas() {
        Agent agent = submitted(dto(List.of("util.calculate", "none"), null), existing(null, null));

        assertThat(agent.getTools()).isEqualTo("util.calculate,none");
    }
}
