package io.lumina.agent.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.agent.api.dto.CreateAgentDTO;
import io.lumina.agent.api.vo.AgentModelDefaultsVO;
import io.lumina.agent.api.vo.AgentVO;
import io.lumina.agent.config.LuminaAgentProperties;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.model.AgentConfig;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.AgentTaskBatchService;
import io.lumina.agent.service.AgentTaskResumeService;
import io.lumina.agent.service.AgentTaskService;
import io.lumina.agent.service.AgentTemplateService;
import io.lumina.agent.service.ConversationService;
import io.lumina.agent.service.IdempotencyGuard;
import io.lumina.agent.service.KnowledgeBaseService;
import io.lumina.common.core.R;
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
 * AgentController 创建 / 更新接口的回写语义
 *
 * <p>编辑表单提交回来的是整份配置：接口回显的 llmConfig 里 API Key 是脱敏后的 null、tools 是数组。
 * 固定住：没有重新输入 Key 就沿用已保存的 Key（主 Provider 与备选 Provider 各自判断）、重新输入了就用新 Key、
 * tools 传空数组表示恢复为全部可用工具而不传表示不改、llmConfig 传空对象表示清除专属配置回到全局默认。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class AgentControllerUpdateTest {

    private static final String SAVED = "{\"modelType\":\"openai\",\"modelName\":\"glm-4-flash\","
            + "\"apiKey\":\"saved-key\",\"baseUrl\":\"https://example.invalid/v1\"}";

    private static final String SAVED_WITH_FALLBACK = "{\"modelType\":\"openai\",\"modelName\":\"glm-4-flash\","
            + "\"apiKey\":\"saved-key\",\"fallbackProviders\":[{\"modelType\":\"zhipu\",\"modelName\":\"glm-4-air\","
            + "\"apiKey\":\"fb-key\",\"baseUrl\":\"https://example.invalid/v1\"}]}";

    @InjectMocks
    private AgentController controller;

    @Mock
    private AgentService agentService;

    @Mock
    private LuminaAgentProperties agentProperties;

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

    // ==================== 备选 Provider ====================

    private static CreateAgentDTO.FallbackProviderDTO fallback(String type, String model, String apiKey, String baseUrl) {
        CreateAgentDTO.FallbackProviderDTO provider = new CreateAgentDTO.FallbackProviderDTO();
        provider.setModelType(type);
        provider.setModelName(model);
        provider.setApiKey(apiKey);
        provider.setBaseUrl(baseUrl);
        return provider;
    }

    @Test
    void fallbackProvidersAreStoredWhereTheRuntimeReadsThem() throws Exception {
        CreateAgentDTO dto = dto(List.of("util.calculate"), "primary-key");
        dto.getLlmConfig().setFallbackProviders(java.util.Arrays.asList(
                fallback("openai", "glm-4-air", "fb-key", "https://example.invalid/v1"),
                fallback("", "", "", ""),   // 没填完的空行
                null));

        Agent agent = submitted(dto, existing(null, "util.calculate"));

        // 运行时按 AgentConfig.LLMConfig 解析落库的 JSON：备选 Provider 要原样读出来
        AgentConfig.LLMConfig parsed = objectMapper.readValue(agent.getLlmConfig(), AgentConfig.LLMConfig.class);
        assertThat(parsed.getModelName()).isEqualTo("glm-4-flash");
        assertThat(parsed.getFallbackProviders()).hasSize(1);
        assertThat(parsed.getFallbackProviders().get(0).getModelType()).isEqualTo("openai");
        assertThat(parsed.getFallbackProviders().get(0).getModelName()).isEqualTo("glm-4-air");
        assertThat(parsed.getFallbackProviders().get(0).getApiKey()).isEqualTo("fb-key");
    }

    @Test
    void aFallbackKeyIsKeptOnlyForTheSameProviderWhenItIsNotEnteredAgain() throws Exception {
        CreateAgentDTO dto = dto(List.of("util.calculate"), "primary-key");
        dto.getLlmConfig().setFallbackProviders(List.of(
                fallback(" zhipu ", "glm-4-air", null, "https://example.invalid/v1"),   // 同一家（协议 + 模型 + 地址）：沿用
                fallback("zhipu", "glm-4-air", null, "https://other.invalid/v1"),       // 换了地址：不是同一家
                fallback("zhipu", "glm-4-air", "typed-key", "https://example.invalid/v1")));  // 重新输入了：用新 Key

        Agent agent = submitted(dto, existing(SAVED_WITH_FALLBACK, "util.calculate"));

        JsonNode stored = objectMapper.readTree(agent.getLlmConfig()).path("fallbackProviders");
        assertThat(stored.get(0).path("apiKey").asText()).isEqualTo("fb-key");
        assertThat(stored.get(1).path("apiKey").asText(null)).isNull();
        assertThat(stored.get(2).path("apiKey").asText()).isEqualTo("typed-key");
    }

    @Test
    void fallbackKeysAreMaskedInTheResponse() throws Exception {
        // Key 都重新输入了：不会去读已保存的配置
        when(agentService.updateAgent(anyLong(), any(Agent.class))).thenAnswer(inv -> inv.getArgument(1));
        CreateAgentDTO dto = dto(List.of("util.calculate"), "new-primary-key");
        dto.getLlmConfig().setFallbackProviders(List.of(
                fallback("zhipu", "glm-4-air", "fb-key", "https://example.invalid/v1")));

        R<AgentVO> response = controller.updateAgent(5L, dto);

        // 回给前端的是整份配置的脱敏版：主 Provider 与备选 Provider 的 Key 都是 null，其余字段照常回显
        JsonNode masked = objectMapper.readTree(response.getData().getLlmConfig());
        assertThat(masked.path("apiKey").isNull()).isTrue();
        assertThat(masked.path("fallbackProviders").get(0).path("apiKey").isNull()).isTrue();
        assertThat(masked.path("fallbackProviders").get(0).path("modelName").asText()).isEqualTo("glm-4-air");
        assertThat(response.getData().getLlmConfig()).doesNotContain("fb-key").doesNotContain("new-primary-key");
    }

    // ==================== 清除专属配置 / 全局默认 ====================

    @Test
    void aBlankConfigOnUpdateClearsTheAgentsOwnModelConfig() {
        CreateAgentDTO dto = dto(List.of("util.calculate"), null);
        dto.setLlmConfig(new CreateAgentDTO.LlmConfigDTO());

        Agent agent = submitted(dto, existing(SAVED_WITH_FALLBACK, "util.calculate"));

        // 空串会落库（null 被 Service 当成"不改"跳过）：运行时按全局默认执行
        assertThat(agent.getLlmConfig()).isEmpty();
    }

    @Test
    void aConfigHoldingOnlyAFallbackProviderIsNotBlank() {
        CreateAgentDTO.LlmConfigDTO config = new CreateAgentDTO.LlmConfigDTO();
        config.setFallbackProviders(List.of(fallback("zhipu", "glm-4-air", null, null)));

        assertThat(AgentController.isBlankConfig(config)).isFalse();
        assertThat(AgentController.isBlankConfig(new CreateAgentDTO.LlmConfigDTO())).isTrue();
    }

    @Test
    void aBlankConfigOnCreateMeansInheritTheGlobalDefault() {
        when(agentService.createAgent(any(Agent.class))).thenAnswer(inv -> inv.getArgument(0));
        CreateAgentDTO dto = dto(List.of("util.calculate"), null);
        dto.setLlmConfig(new CreateAgentDTO.LlmConfigDTO());

        controller.createAgent(dto);

        ArgumentCaptor<Agent> captor = ArgumentCaptor.forClass(Agent.class);
        verify(agentService).createAgent(captor.capture());
        // 不落一段"什么都没有"的 JSON：运行时空配置 = 全局默认
        assertThat(captor.getValue().getLlmConfig()).isNull();
    }

    @Test
    void modelDefaultsTellWhetherTheGlobalKeyIsConfiguredWithoutExposingIt() throws Exception {
        LuminaAgentProperties.LLMConfig global = new LuminaAgentProperties.LLMConfig();
        global.setType("openai");
        global.setModel("deepseek-v4");
        global.setApiKey("global-secret");
        when(agentProperties.getLlm()).thenReturn(global);

        AgentModelDefaultsVO vo = controller.getModelDefaults().getData();

        assertThat(vo.getModelType()).isEqualTo("openai");
        assertThat(vo.getModelName()).isEqualTo("deepseek-v4");
        assertThat(vo.isApiKeyConfigured()).isTrue();
        assertThat(objectMapper.writeValueAsString(vo)).doesNotContain("global-secret");

        LuminaAgentProperties.LLMConfig unconfigured = new LuminaAgentProperties.LLMConfig();
        unconfigured.setApiKey("  ");
        assertThat(AgentController.toModelDefaults(unconfigured).isApiKeyConfigured()).isFalse();
    }
}
