package io.lumina.agent.mcp.server.tool;

import io.lumina.agent.mcp.server.LuminaMcpTool;
import io.lumina.agent.mcp.server.McpToolException;
import io.lumina.agent.mcp.server.McpToolSupport;
import io.lumina.agent.model.ExecuteResult;
import io.lumina.agent.service.AgentService;
import io.lumina.common.core.BaseContext;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * MCP 工具：同步执行 Agent 并返回最终回答
 *
 * <p>会话模式只接受 PLAN / BUILD：MCP 客户端没有交互式审批界面，YOLO 不对外开放；
 * BUILD 下非只读工具仍走通知审批链路。
 *
 * <p>不接受 Agent 凭据：凭据只能执行自身绑定的 Agent（AgentService 的最小权限边界），经 MCP 调用本工具
 * 恒为自执行——除了让 Agent 一层层调用自己、耗尽 Token 与线程之外没有别的用途。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Component
public class ExecuteAgentTool implements LuminaMcpTool {

    static final int MAX_TASK_LENGTH = 8000;

    private static final Set<String> ALLOWED_SESSION_MODES = Set.of("PLAN", "BUILD");

    private final AgentService agentService;

    public ExecuteAgentTool(AgentService agentService) {
        this.agentService = agentService;
    }

    @Override
    public String name() {
        return "lumina_execute_agent";
    }

    @Override
    public String title() {
        return "Execute a Lumina agent";
    }

    @Override
    public String description() {
        return "Run a Lumina agent with a task and return its final answer. This call blocks until the agent finishes. "
                + "sessionMode: PLAN only allows provably read-only tools; BUILD (default) requires approval for "
                + "non-read-only tools.";
    }

    @Override
    public String inputSchema() {
        Map<String, String> props = new LinkedHashMap<>();
        props.put("agentId", McpToolSupport.prop("integer", "Agent id, from lumina_list_agents"));
        props.put("task", McpToolSupport.prop("string", "The task or question for the agent (max 8000 characters)"));
        props.put("sessionMode", McpToolSupport.enumProp("Tool safety mode", "PLAN", "BUILD"));
        return McpToolSupport.schema(props, "agentId", "task");
    }

    @Override
    public String[] requiredPermissions() {
        return new String[]{"agent:execute"};
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public boolean destructive() {
        return false;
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
        if (BaseContext.getCallerAgentId() != null) {
            throw new McpToolException("Agent credentials cannot call lumina_execute_agent: the credential may only "
                    + "target its own agent, which would recurse. Use a user API token instead.");
        }
        Long agentId = longArg(args, "agentId");
        if (agentId == null || agentId <= 0) {
            throw new McpToolException(missing("agentId") + " (positive integer)");
        }
        String task = stringArg(args, "task");
        if (task == null || task.isBlank()) {
            throw new McpToolException(missing("task"));
        }
        if (task.length() > MAX_TASK_LENGTH) {
            throw new McpToolException("task exceeds " + MAX_TASK_LENGTH + " characters");
        }
        String sessionMode = stringArg(args, "sessionMode");
        if (sessionMode != null) {
            sessionMode = sessionMode.trim().toUpperCase(java.util.Locale.ROOT);
            if (!ALLOWED_SESSION_MODES.contains(sessionMode)) {
                throw new McpToolException("sessionMode must be one of " + ALLOWED_SESSION_MODES);
            }
        }

        long start = System.currentTimeMillis();
        ExecuteResult result = agentService.executeAgentForResult(agentId, task, null, sessionMode);
        Map<String, Object> usage = null;
        if (result != null && result.getTokenUsage() != null) {
            usage = McpToolSupport.obj(
                    "promptTokens", result.getTokenUsage().getPromptTokens(),
                    "completionTokens", result.getTokenUsage().getCompletionTokens(),
                    "totalTokens", result.getTokenUsage().getTotalTokens());
        }
        return McpToolSupport.obj(
                "success", result != null && Boolean.TRUE.equals(result.getSuccess()),
                "result", result != null ? result.getResult() : null,
                "error", result != null ? result.getError() : null,
                "durationMs", System.currentTimeMillis() - start,
                "tokenUsage", usage);
    }
}
