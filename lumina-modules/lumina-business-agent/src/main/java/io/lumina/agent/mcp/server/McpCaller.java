package io.lumina.agent.mcp.server;

import io.lumina.common.core.BaseContext;

import java.util.Arrays;

/**
 * MCP 请求的调用方主体快照
 *
 * <p>认证由现有过滤器链完成（JWT / {@code sk-} API Token / {@code sk-agent-} 凭据），本类在请求进入 MCP 传输前
 * 把 {@link BaseContext} 里的身份固化下来，放进 {@code McpTransportContext}；工具执行前再据此恢复上下文
 * （租户隔离与权限判定都读 BaseContext）。无状态端点每个请求独立认证，不保留跨请求的会话。
 *
 * @param tenantId      租户
 * @param userId        用户 ID；Agent 凭据调用时为空
 * @param agentId       Agent 凭据绑定的 Agent ID；用户调用时为空
 * @param callerAgentId 调用方 Agent 身份（仅 Agent 凭据调用时非空，用于最小权限边界）
 * @param username      用户名或 Agent 名称
 * @param roles         角色
 * @param permissions   权限（API Token 的 scope 作为权限下发）
 * @author Lumina Team
 * @since 3.15.0
 */
public record McpCaller(Long tenantId, Long userId, Long agentId, Long callerAgentId, String username,
                        String[] roles, String[] permissions) {

    /**
     * 从当前线程的 BaseContext 读取；未认证（既无用户也无 Agent 身份）返回 null
     */
    public static McpCaller current() {
        if (BaseContext.getUserId() == null && BaseContext.getAgentId() == null) {
            return null;
        }
        return new McpCaller(BaseContext.getTenantId(), BaseContext.getUserId(), BaseContext.getAgentId(),
                BaseContext.getCallerAgentId(), BaseContext.getUsername(), BaseContext.getRoles(),
                BaseContext.getPermissions());
    }

    /**
     * 是否以 Agent 凭据身份调用
     */
    public boolean isAgentCredential() {
        return callerAgentId != null;
    }

    /**
     * 在当前线程恢复上下文（工具执行前调用）
     */
    public void apply() {
        BaseContext.initFromHeaders(stringify(userId), username, stringify(tenantId), join(roles),
                join(permissions), stringify(agentId));
    }

    private static String stringify(Long value) {
        return value != null ? String.valueOf(value) : null;
    }

    private static String join(String[] values) {
        return values != null && values.length > 0 ? String.join(",", Arrays.asList(values)) : null;
    }
}
