package io.lumina.agent.mcp.server.tool;

import io.lumina.agent.api.dto.ExecuteWorkflowDTO;
import io.lumina.agent.infrastructure.entity.WorkflowInstanceDO;
import io.lumina.agent.mcp.server.LuminaMcpTool;
import io.lumina.agent.mcp.server.McpToolException;
import io.lumina.agent.mcp.server.McpToolSupport;
import io.lumina.agent.service.WorkflowService;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * MCP 工具：触发已发布的工作流
 *
 * <p>工作流可能写业务数据，注解为 destructiveHint=true；是否真的有副作用取决于工作流定义。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Component
public class RunWorkflowTool implements LuminaMcpTool {

    private final WorkflowService workflowService;

    public RunWorkflowTool(WorkflowService workflowService) {
        this.workflowService = workflowService;
    }

    @Override
    public String name() {
        return "lumina_run_workflow";
    }

    @Override
    public String title() {
        return "Run a published Lumina workflow";
    }

    @Override
    public String description() {
        return "Start a published workflow with the given inputs and return the resulting instance "
                + "(instanceId, status, output). The call blocks until the workflow run finishes. "
                + "Depending on its definition, a workflow may write business data or call external systems.";
    }

    @Override
    public String inputSchema() {
        Map<String, String> props = new LinkedHashMap<>();
        props.put("workflowId", McpToolSupport.prop("integer", "Workflow id, from lumina_list_workflows"));
        props.put("inputs", "{\"type\":\"object\",\"description\":\"Workflow input variables "
                + "(object of name → value), as defined by the workflow\",\"additionalProperties\":true}");
        return McpToolSupport.schema(props, "workflowId");
    }

    @Override
    public String[] requiredPermissions() {
        return new String[]{"workflow:execute"};
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public boolean destructive() {
        return true;
    }

    @Override
    public boolean idempotent() {
        return false;
    }

    @Override
    public boolean openWorld() {
        return true;
    }

    @Override
    public Object call(Map<String, Object> args) {
        Long workflowId = longArg(args, "workflowId");
        if (workflowId == null || workflowId <= 0) {
            throw new McpToolException(missing("workflowId") + " (positive integer)");
        }
        Map<String, Object> inputs = mapArg(args, "inputs");
        if (args != null && args.containsKey("inputs") && inputs == null) {
            throw new McpToolException("inputs must be an object");
        }
        ExecuteWorkflowDTO dto = new ExecuteWorkflowDTO();
        dto.setInputs(inputs != null ? inputs : new LinkedHashMap<>());

        WorkflowInstanceDO instance = workflowService.execute(workflowId, dto);
        if (instance == null) {
            return McpToolSupport.obj("success", false);
        }
        return McpToolSupport.obj(
                "instanceId", instance.getId(),
                "definitionId", instance.getDefinitionId(),
                "definitionName", instance.getDefinitionName(),
                "definitionVersion", instance.getDefinitionVersion(),
                "status", instance.getStatus(),
                "output", instance.getOutputData(),
                "errorMessage", instance.getErrorMessage(),
                "success", !"FAILED".equals(instance.getStatus()));
    }
}
