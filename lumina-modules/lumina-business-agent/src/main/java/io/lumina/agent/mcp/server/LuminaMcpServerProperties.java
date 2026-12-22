package io.lumina.agent.mcp.server;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Lumina 作为 MCP Server 的端点配置（{@code lumina.mcp.server.*}）
 *
 * <p>与客户端配置 {@code lumina.mcp.*}（{@code McpServerProperties}，连接外部 MCP Server）同前缀不同层级：
 * 本类只管"把 Lumina 自己暴露为 MCP Server"。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
@Component
@ConfigurationProperties(prefix = "lumina.mcp.server")
public class LuminaMcpServerProperties {

    /** 是否启用 MCP Server 端点 */
    private boolean enabled = true;

    /** Streamable HTTP 端点路径（相对于应用根） */
    private String endpoint = "/mcp";

    /** 服务端信息（initialize 返回的 serverInfo） */
    private String name = "lumina";

    private String version = "3.15.0";

    /** 给客户端看的说明 */
    private String instructions = "Lumina is an enterprise agent platform. Use lumina_list_agents to discover "
            + "agents, then lumina_execute_agent to run one; lumina_list_workflows / lumina_run_workflow to run "
            + "published workflows; lumina_search_knowledge and lumina_list_skills to retrieve knowledge and skills.";

    /**
     * 允许的浏览器来源（Origin 头）。MCP 客户端不是浏览器，正常请求不带 Origin；
     * 一旦带 Origin 就必须命中白名单，否则 403（SDK 的 HTTP 传输自身不校验 Origin，需在此叠加，防 DNS rebinding）
     */
    private List<String> allowedOrigins = new ArrayList<>();

    /**
     * 允许的 Host 头（含端口）。留空不校验；生产建议配置（进一步收紧 DNS rebinding 面）
     */
    private List<String> allowedHosts = new ArrayList<>();
}
