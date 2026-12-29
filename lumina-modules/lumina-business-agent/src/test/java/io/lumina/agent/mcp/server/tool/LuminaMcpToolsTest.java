package io.lumina.agent.mcp.server.tool;

import io.lumina.agent.api.dto.ExecuteWorkflowDTO;
import io.lumina.agent.api.vo.SkillVO;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.infrastructure.entity.WorkflowDefinitionDO;
import io.lumina.agent.infrastructure.entity.WorkflowInstanceDO;
import io.lumina.agent.mcp.server.LuminaMcpTool;
import io.lumina.agent.mcp.server.McpToolException;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.KnowledgeService;
import io.lumina.agent.service.SkillService;
import io.lumina.agent.service.WorkflowService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.PageResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MCP 工具的参数校验与结果映射测试
 *
 * <p>MCP 客户端传来的参数只保证符合 JSON Schema 的形状（多数客户端连这一点都不保证），不保证类型正确：
 * 这里固定住每个工具的边界——缺参、非法值、超长输入都以 {@link McpToolException} 收口，不会把半截参数带进服务层。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LuminaMcpToolsTest {

    @Mock
    private AgentService agentService;

    @Mock
    private WorkflowService workflowService;

    @Mock
    private KnowledgeService knowledgeService;

    @Mock
    private SkillService skillService;

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    // ==================== lumina_execute_agent ====================

    @Test
    void executeAgentValidatesItsArgumentsBeforeTouchingTheService() {
        ExecuteAgentTool tool = new ExecuteAgentTool(agentService);

        assertThatThrownBy(() -> tool.call(Map.of("task", "hi")))
                .isInstanceOf(McpToolException.class).hasMessageContaining("agentId");
        assertThatThrownBy(() -> tool.call(Map.of("agentId", 0, "task", "hi")))
                .isInstanceOf(McpToolException.class).hasMessageContaining("positive integer");
        assertThatThrownBy(() -> tool.call(Map.of("agentId", "abc", "task", "hi")))
                .isInstanceOf(McpToolException.class).hasMessageContaining("agentId");
        assertThatThrownBy(() -> tool.call(Map.of("agentId", 5, "task", "  ")))
                .isInstanceOf(McpToolException.class).hasMessageContaining("task");
        assertThatThrownBy(() -> tool.call(Map.of("agentId", 5, "task", "x".repeat(ExecuteAgentTool.MAX_TASK_LENGTH + 1))))
                .isInstanceOf(McpToolException.class).hasMessageContaining("8000");
        assertThatThrownBy(() -> tool.call(null)).isInstanceOf(McpToolException.class);

        verify(agentService, never()).executeAgentForResult(any(), any(), any(), any());
    }

    @Test
    void executeAgentNeverRunsInYoloMode() {
        ExecuteAgentTool tool = new ExecuteAgentTool(agentService);

        // MCP 客户端没有交互式审批界面：只开放 PLAN / BUILD，大小写与空白归一化后仍不在名单里的一律拒绝
        assertThatThrownBy(() -> tool.call(Map.of("agentId", 5, "task", "hi", "sessionMode", "YOLO")))
                .isInstanceOf(McpToolException.class).hasMessageContaining("sessionMode");
        assertThatThrownBy(() -> tool.call(Map.of("agentId", 5, "task", "hi", "sessionMode", " yolo ")))
                .isInstanceOf(McpToolException.class).hasMessageContaining("sessionMode");

        verify(agentService, never()).executeAgentForResult(any(), any(), any(), any());
    }

    @Test
    void executeAgentNormalizesTheSessionModeAndDelegates() {
        ExecuteAgentTool tool = new ExecuteAgentTool(agentService);
        when(agentService.executeAgentForResult(5L, "总结这份周报", null, "PLAN")).thenReturn(new ExecuteResult());

        tool.call(Map.of("agentId", "5", "task", "总结这份周报", "sessionMode", " plan "));

        verify(agentService).executeAgentForResult(5L, "总结这份周报", null, "PLAN");
    }

    @Test
    void executeAgentDefaultsToTheServiceDefaultWhenNoModeIsGiven() {
        ExecuteAgentTool tool = new ExecuteAgentTool(agentService);
        when(agentService.executeAgentForResult(5L, "hi", null, null)).thenReturn(new ExecuteResult());

        tool.call(Map.of("agentId", 5, "task", "hi"));

        verify(agentService).executeAgentForResult(5L, "hi", null, null);
    }

    @Test
    void agentCredentialsCannotExecuteThroughMcp() {
        // Agent 凭据只能执行自身绑定的 Agent：经 MCP 调用恒为自执行，除了一层层递归调用自己之外没有用途
        ExecuteAgentTool tool = new ExecuteAgentTool(agentService);
        BaseContext.initFromHeaders(null, "客服助手", "3", "AGENT_CLIENT", "agent:execute", "42");

        assertThatThrownBy(() -> tool.call(Map.of("agentId", 42, "task", "hi")))
                .isInstanceOf(McpToolException.class)
                .hasMessageContaining("Agent credentials cannot call lumina_execute_agent");

        verify(agentService, never()).executeAgentForResult(any(), any(), any(), any());
    }

    @Test
    void executeAgentMapsTheResultAndTokenUsage() {
        ExecuteAgentTool tool = new ExecuteAgentTool(agentService);
        ExecuteResult execution = new ExecuteResult();
        execution.setSuccess(true);
        execution.setResult("周报要点：……");
        ExecuteResult.TokenUsage usage = new ExecuteResult.TokenUsage();
        usage.setPromptTokens(120);
        usage.setCompletionTokens(80);
        usage.setTotalTokens(200);
        execution.setTokenUsage(usage);
        when(agentService.executeAgentForResult(5L, "hi", null, null)).thenReturn(execution);

        Map<String, Object> mapped = (Map<String, Object>) tool.call(Map.of("agentId", 5, "task", "hi"));

        assertThat(mapped).containsEntry("success", true).containsEntry("result", "周报要点：……");
        assertThat(mapped.get("error")).isNull();
        assertThat((Map<String, Object>) mapped.get("tokenUsage"))
                .containsEntry("promptTokens", 120).containsEntry("completionTokens", 80).containsEntry("totalTokens", 200);
        assertThat((Long) mapped.get("durationMs")).isGreaterThanOrEqualTo(0);
    }

    @Test
    void executeAgentReportsAFailedRunAsDataNotAsAnError() {
        ExecuteAgentTool tool = new ExecuteAgentTool(agentService);
        ExecuteResult execution = new ExecuteResult();
        execution.setSuccess(false);
        execution.setError("budget exceeded");
        when(agentService.executeAgentForResult(5L, "hi", null, null)).thenReturn(execution);

        Map<String, Object> mapped = (Map<String, Object>) tool.call(Map.of("agentId", 5, "task", "hi"));

        // 工具调用本身成功完成，Agent 没跑成是业务结果：不能变成 isError，否则客户端模型看不到失败原因
        assertThat(mapped).containsEntry("success", false).containsEntry("error", "budget exceeded");
        assertThat(mapped.get("tokenUsage")).isNull();
    }

    // ==================== lumina_run_workflow ====================

    @Test
    void runWorkflowValidatesItsArguments() {
        RunWorkflowTool tool = new RunWorkflowTool(workflowService);

        assertThatThrownBy(() -> tool.call(Map.of()))
                .isInstanceOf(McpToolException.class).hasMessageContaining("workflowId");
        assertThatThrownBy(() -> tool.call(Map.of("workflowId", -1)))
                .isInstanceOf(McpToolException.class).hasMessageContaining("positive integer");
        assertThatThrownBy(() -> tool.call(Map.of("workflowId", 9, "inputs", "not-an-object")))
                .isInstanceOf(McpToolException.class).hasMessageContaining("inputs must be an object");

        verify(workflowService, never()).execute(any(), any());
    }

    @Test
    void runWorkflowPassesTheInputsToTheService() {
        RunWorkflowTool tool = new RunWorkflowTool(workflowService);
        WorkflowInstanceDO instance = runningInstance("COMPLETED");
        when(workflowService.execute(eq(9L), any())).thenReturn(instance);

        Map<String, Object> mapped = (Map<String, Object>) tool.call(
                Map.of("workflowId", 9L, "inputs", Map.of("city", "杭州")));

        ArgumentCaptor<ExecuteWorkflowDTO> dto = ArgumentCaptor.forClass(ExecuteWorkflowDTO.class);
        verify(workflowService).execute(eq(9L), dto.capture());
        assertThat(dto.getValue().getInputs()).containsEntry("city", "杭州");
        assertThat(mapped).containsEntry("instanceId", 77L).containsEntry("status", "COMPLETED")
                .containsEntry("success", true).containsEntry("output", "{\"summary\":\"ok\"}");
    }

    @Test
    void runWorkflowDefaultsMissingInputsToAnEmptyObject() {
        RunWorkflowTool tool = new RunWorkflowTool(workflowService);
        when(workflowService.execute(eq(9L), any())).thenReturn(runningInstance("COMPLETED"));

        tool.call(Map.of("workflowId", 9));

        ArgumentCaptor<ExecuteWorkflowDTO> dto = ArgumentCaptor.forClass(ExecuteWorkflowDTO.class);
        verify(workflowService).execute(eq(9L), dto.capture());
        assertThat(dto.getValue().getInputs()).isNotNull().isEmpty();
    }

    @Test
    void runWorkflowReportsFailedRuns() {
        RunWorkflowTool tool = new RunWorkflowTool(workflowService);
        WorkflowInstanceDO failed = runningInstance("FAILED");
        failed.setErrorMessage("node 'http' timed out");
        when(workflowService.execute(eq(9L), any())).thenReturn(failed);

        Map<String, Object> mapped = (Map<String, Object>) tool.call(Map.of("workflowId", 9));

        assertThat(mapped).containsEntry("success", false).containsEntry("errorMessage", "node 'http' timed out");
    }

    @Test
    void runWorkflowReportsAMissingInstanceAsFailure() {
        RunWorkflowTool tool = new RunWorkflowTool(workflowService);
        when(workflowService.execute(eq(9L), any())).thenReturn(null);

        assertThat((Map<String, Object>) tool.call(Map.of("workflowId", 9))).containsEntry("success", false);
    }

    // ==================== lumina_list_agents / lumina_list_workflows ====================

    @Test
    void listAgentsReturnsOnlyActiveAgentsWithCatalogFields() {
        ListAgentsTool tool = new ListAgentsTool(agentService);
        when(agentService.pageAgents(null, null, 1, ListAgentsTool.MAX_PAGE_SIZE)).thenReturn(PageResult.of(
                Arrays.asList(agent(1L, "周报助手", 1), agent(2L, "已停用", 0), agent(3L, "知识问答", 1), null),
                4L, 1, 100));

        Map<String, Object> mapped = (Map<String, Object>) tool.call(Map.of());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> agents = (List<Map<String, Object>>) mapped.get("agents");
        assertThat(agents).extracting(a -> a.get("name")).containsExactly("周报助手", "知识问答");
        assertThat(agents.get(0)).containsOnlyKeys("id", "name", "type", "description")
                .containsEntry("id", 1L).containsEntry("type", "REACT");
        assertThat(mapped.get("total")).isEqualTo(2);
        verify(agentService).pageAgents(null, null, 1, 100);
    }

    @Test
    void listAgentsHandlesAnEmptyAndANullPage() {
        ListAgentsTool tool = new ListAgentsTool(agentService);
        when(agentService.pageAgents(null, null, 1, 100)).thenReturn(null);

        assertThat((Map<String, Object>) tool.call(Map.of())).containsEntry("total", 0);

        when(agentService.pageAgents(null, null, 1, 100)).thenReturn(PageResult.empty());
        @SuppressWarnings("unchecked")
        Map<String, Object> mapped = (Map<String, Object>) tool.call(Map.of());
        assertThat((List<?>) mapped.get("agents")).isEmpty();
    }

    @Test
    void listWorkflowsListsOnlyPublishedDefinitions() {
        ListWorkflowsTool tool = new ListWorkflowsTool(workflowService);
        WorkflowDefinitionDO definition = new WorkflowDefinitionDO();
        definition.setId(9L);
        definition.setName("日报");
        definition.setDescription("生成日报");
        definition.setVersion(3);
        when(workflowService.list(null, 1, 1, 100)).thenReturn(PageResult.of(List.of(definition), 1L, 1, 100));

        Map<String, Object> mapped = (Map<String, Object>) tool.call(Map.of());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> workflows = (List<Map<String, Object>>) mapped.get("workflows");
        assertThat(workflows).hasSize(1);
        assertThat(workflows.get(0)).containsEntry("id", 9L).containsEntry("version", 3);
        // 已发布状态由服务层按 status=1 过滤，不让客户端自己决定看什么状态
        verify(workflowService).list(null, 1, 1, 100);
    }

    // ==================== lumina_search_knowledge ====================

    @Test
    void searchKnowledgeValidatesAndClampsItsArguments() {
        SearchKnowledgeTool tool = new SearchKnowledgeTool(knowledgeService);
        when(knowledgeService.search(any(), anyInt())).thenReturn(List.of());

        assertThatThrownBy(() -> tool.call(Map.of("query", "  ")))
                .isInstanceOf(McpToolException.class).hasMessageContaining("query");
        assertThatThrownBy(() -> tool.call(Map.of("query", "x".repeat(SearchKnowledgeTool.MAX_QUERY_LENGTH + 1))))
                .isInstanceOf(McpToolException.class).hasMessageContaining("500");
        assertThatThrownBy(() -> tool.call(Map.of("query", "退款政策", "limit", 0)))
                .isInstanceOf(McpToolException.class).hasMessageContaining("limit");
        verify(knowledgeService, never()).search(any(), anyInt());

        tool.call(Map.of("query", " 退款政策 ", "limit", 999));
        verify(knowledgeService).search("退款政策", SearchKnowledgeTool.MAX_LIMIT);

        tool.call(Map.of("query", "退款政策"));
        verify(knowledgeService).search("退款政策", SearchKnowledgeTool.DEFAULT_LIMIT);
    }

    @Test
    void searchKnowledgeTruncatesChunkContentToProtectTheClientsContext() {
        SearchKnowledgeTool tool = new SearchKnowledgeTool(knowledgeService);
        Map<String, Object> hit = new HashMap<>();
        hit.put("content", "长".repeat(SearchKnowledgeTool.MAX_CONTENT_LENGTH + 500));
        hit.put("score", 0.91);
        hit.put("knowledgeBaseName", "售后手册");
        when(knowledgeService.search("退货", 5)).thenReturn(List.of(hit));

        Map<String, Object> mapped = (Map<String, Object>) tool.call(Map.of("query", "退货"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> results = (List<Map<String, Object>>) mapped.get("results");
        assertThat(results.get(0).get("content").toString()).hasSize(SearchKnowledgeTool.MAX_CONTENT_LENGTH);
        assertThat(results.get(0)).containsEntry("score", 0.91).containsEntry("knowledgeBaseName", "售后手册");
        assertThat(mapped).containsEntry("query", "退货").containsEntry("total", 1);
    }

    @Test
    void searchKnowledgeToleratesANullResult() {
        SearchKnowledgeTool tool = new SearchKnowledgeTool(knowledgeService);
        when(knowledgeService.search("空", 5)).thenReturn(null);

        Map<String, Object> mapped = (Map<String, Object>) tool.call(Map.of("query", "空"));

        assertThat((List<?>) mapped.get("results")).isEmpty();
        assertThat(mapped.get("total")).isEqualTo(0);
    }

    // ==================== lumina_list_skills ====================

    @Test
    void listSkillsReturnsCatalogMetadataNotSkillBodies() {
        ListSkillsTool tool = new ListSkillsTool(skillService);
        SkillVO skill = new SkillVO();
        skill.setId(3L);
        skill.setName("browser-control");
        skill.setDescription("浏览器控制");
        skill.setWhenToUse("需要打开网页时");
        skill.setContent("---\nname: browser-control\n---\n正文……");
        skill.setEnabled(true);
        when(skillService.list(null, 1, 50)).thenReturn(Arrays.asList(skill, null));

        Map<String, Object> mapped = (Map<String, Object>) tool.call(Map.of());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> skills = (List<Map<String, Object>>) mapped.get("skills");
        assertThat(skills).hasSize(1);
        // 技能正文由 Agent 运行时经 loadSkill 加载，目录工具不下发
        assertThat(skills.get(0)).containsOnlyKeys("id", "name", "description", "whenToUse", "enabled")
                .containsEntry("whenToUse", "需要打开网页时").containsEntry("enabled", true);
    }

    @Test
    void listSkillsClampsPagingAndNormalizesTheNameFilter() {
        ListSkillsTool tool = new ListSkillsTool(skillService);
        when(skillService.list(null, 2, 100)).thenReturn(List.of());

        tool.call(Map.of("name", "   ", "pageNum", 2, "pageSize", 500));

        verify(skillService).list(null, 2, 100);

        assertThatThrownBy(() -> tool.call(Map.of("pageNum", 0)))
                .isInstanceOf(McpToolException.class).hasMessageContaining("positive");
        assertThatThrownBy(() -> tool.call(Map.of("pageSize", -3)))
                .isInstanceOf(McpToolException.class).hasMessageContaining("positive");
    }

    // ==================== 辅助 ====================

    private static Agent agent(Long id, String name, int status) {
        Agent agent = new Agent();
        agent.setAgentId(id);
        agent.setAgentName(name);
        agent.setAgentType("REACT");
        agent.setDescription(name + " 的说明");
        agent.setStatus(status);
        return agent;
    }

    private static WorkflowInstanceDO runningInstance(String status) {
        WorkflowInstanceDO instance = new WorkflowInstanceDO();
        instance.setId(77L);
        instance.setDefinitionId(9L);
        instance.setDefinitionName("日报");
        instance.setDefinitionVersion(3);
        instance.setStatus(status);
        instance.setOutputData("{\"summary\":\"ok\"}");
        return instance;
    }
}
