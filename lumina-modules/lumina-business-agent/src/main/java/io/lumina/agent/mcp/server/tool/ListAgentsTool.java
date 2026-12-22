package io.lumina.agent.mcp.server.tool;

import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.mcp.server.LuminaMcpTool;
import io.lumina.agent.mcp.server.McpToolSupport;
import io.lumina.agent.service.AgentService;
import io.lumina.common.core.PageResult;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * MCP 工具：列出当前主体可见、可执行的 Agent
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Component
public class ListAgentsTool implements LuminaMcpTool {

    static final int MAX_PAGE_SIZE = 100;

    private final AgentService agentService;

    public ListAgentsTool(AgentService agentService) {
        this.agentService = agentService;
    }

    @Override
    public String name() {
        return "lumina_list_agents";
    }

    @Override
    public String title() {
        return "List Lumina agents";
    }

    @Override
    public String description() {
        return "List the agents available to the caller (id, name, type, description). "
                + "Use the returned id as the agentId argument of lumina_execute_agent.";
    }

    @Override
    public String inputSchema() {
        return "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}";
    }

    @Override
    public String[] requiredPermissions() {
        // 发现类：能执行 Agent 的主体（API Token 默认 scope）必须能发现 Agent
        return new String[]{"agent:list", "agent:execute"};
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
    public Object call(Map<String, Object> args) {
        PageResult<Agent> page = agentService.pageAgents(null, null, 1, MAX_PAGE_SIZE);
        List<Map<String, Object>> agents = new ArrayList<>();
        if (page != null && page.getList() != null) {
            for (Agent agent : page.getList()) {
                if (agent == null || !agent.isActive()) {
                    continue;
                }
                agents.add(McpToolSupport.obj(
                        "id", agent.getAgentId(),
                        "name", agent.getAgentName(),
                        "type", agent.getAgentType(),
                        "description", agent.getDescription()));
            }
        }
        return McpToolSupport.obj("agents", agents, "total", agents.size());
    }
}
