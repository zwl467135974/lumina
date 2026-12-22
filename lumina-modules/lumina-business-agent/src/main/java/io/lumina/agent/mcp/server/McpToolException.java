package io.lumina.agent.mcp.server;

/**
 * 工具参数或执行错误（转为 {@code isError=true} 的 CallToolResult，不中断会话）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public class McpToolException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public McpToolException(String message) {
        super(message);
    }
}
