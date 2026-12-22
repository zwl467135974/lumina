package io.lumina.agent.mcp.server.tool;

import io.lumina.agent.mcp.server.LuminaMcpTool;
import io.lumina.agent.mcp.server.McpToolSupport;
import io.lumina.agent.service.WorkflowService;
import io.lumina.common.core.PageResult;
import io.lumina.agent.infrastructure.entity.WorkflowDefinitionDO;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * MCP 工具：列出已发布的工作流
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Component
public class ListWorkflowsTool implements LuminaMcpTool {

    /** lumina_workflow_definition.status：1 = 已发布 */
    static final int STATUS_PUBLISHED = 1;

    static final int MAX_PAGE_SIZE = 100;

    private final WorkflowService workflowService;

    public ListWorkflowsTool(WorkflowService workflowService) {
        this.workflowService = workflowService;
    }

    @Override
    public String name() {
        return "lumina_list_workflows";
    }

    @Override
    public String title() {
        return "List published Lumina workflows";
    }

    @Override
    public String description() {
        return "List the published workflows the caller can run (id, name, description, version). "
                + "Use the returned id as the workflowId argument of lumina_run_workflow.";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}";
    }

    @Override
    public String[] requiredPermissions() {
        // 发现类：能执行工作流的主体必须能发现已发布的工作流
        return new String[]{"workflow:list", "workflow:execute"};
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    @Override
    public boolean destructive() {
        return false;
    }

    @Override
    public boolean idempotent() {
        return true;
    }

    @Override
    public boolean openWorld() {
        return false;
    }

    @Override
    public Object call(java.util.Map<String, Object> args) {
        PageResult<WorkflowDefinitionDO> page = workflowService.list(null, STATUS_PUBLISHED, 1, MAX_PAGE_SIZE);
        List<Object> workflows = new ArrayList<>();
        if (page != null && page.getList() != null) {
            for (WorkflowDefinitionDO definition : page.getList()) {
                workflows.add(McpToolSupport.obj(
                        "id", definition.getId(),
                        "name", definition.getName(),
                        "description", definition.getDescription(),
                        "version", definition.getVersion()));
            }
        }
        return McpToolSupport.obj("workflows", workflows, "total", workflows.size());
    }
}
