package io.lumina.agent.mcp.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.framework.web.GatewayTrustInterceptor;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import java.util.Map;

/**
 * Lumina 作为 MCP Server（路线图 A2）：Streamable HTTP 无状态端点
 *
 * <p>选无状态（{@code HttpServletStatelessServerTransport}）而非带会话的 Streamable HTTP：
 * <ul>
 *   <li>网关后多实例轮询时不需要粘性会话；</li>
 *   <li>每个请求独立认证，不存在"会话被另一个 Token 接管"的面；</li>
 *   <li>服务端不保留会话状态，没有会话回收的泄漏问题。</li>
 * </ul>
 * 代价：不支持服务端主动通知（GET 事件流返回 405），工具调用结果随 POST 响应返回。工具集是静态的，不需要会话状态。
 *
 * <p>装配顺序：{@link McpTransportShieldFilter}（响应护栏）→ {@link McpGuardFilter}（认证/Origin/Host 守卫）
 * → SDK 传输 Servlet → {@link McpToolCatalog}。
 *
 * <p>SDK 版本必须与 agentscope 声明的一致（0.17.0）：0.11.x 的服务端路径依赖 json-schema-validator 1.x，
 * 而 AgentScope 的 ToolValidator 依赖 2.x，同一类路径上二者只能活一个。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Configuration
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "lumina.mcp.server", name = "enabled", havingValue = "true", matchIfMissing = true)
public class McpServerConfig {

    private final LuminaMcpServerProperties properties;

    private final McpToolCatalog catalog;

    private final ObjectMapper objectMapper;

    private final GatewayTrustInterceptor gatewayTrust;

    /**
     * 沿用应用的 Jackson 配置：MCP 面上的序列化与 REST 面保持同一套规则
     */
    private McpJsonMapper jsonMapper() {
        return new JacksonMcpJsonMapper(objectMapper);
    }

    /**
     * 传输 Servlet：每个请求由守卫固化调用方主体，这里把它带进工具调用上下文
     */
    @Bean(destroyMethod = "")
    public HttpServletStatelessServerTransport luminaMcpTransport() {
        return HttpServletStatelessServerTransport.builder()
                .jsonMapper(jsonMapper())
                .messageEndpoint(properties.getEndpoint())
                .contextExtractor((HttpServletRequest request) ->
                        request.getAttribute(McpGuardFilter.CALLER_ATTRIBUTE) instanceof McpCaller caller
                                ? McpTransportContext.create(Map.of(McpToolCatalog.CALLER_KEY, caller))
                                : McpTransportContext.EMPTY)
                .build();
    }

    @Bean(destroyMethod = "close")
    public McpStatelessSyncServer luminaMcpServer(HttpServletStatelessServerTransport transport) {
        McpStatelessSyncServer server = McpServer.sync(transport)
                .serverInfo(properties.getName(), properties.getVersion())
                .instructions(properties.getInstructions())
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .tools(catalog.specifications())
                // 工具在请求线程内联执行：BaseContext（租户/权限）在调用期间始终有效
                .immediateExecution(true)
                .build();
        log.info("MCP Server 已启用: endpoint={}, tools={}", properties.getEndpoint(),
                catalog.tools().stream().map(LuminaMcpTool::name).toList());
        return server;
    }

    @Bean
    public ServletRegistrationBean<HttpServletStatelessServerTransport> luminaMcpServletRegistration(
            HttpServletStatelessServerTransport transport) {
        ServletRegistrationBean<HttpServletStatelessServerTransport> registration =
                new ServletRegistrationBean<>(transport, properties.getEndpoint());
        registration.setName("luminaMcpTransport");
        registration.setLoadOnStartup(1);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<McpGuardFilter> luminaMcpGuardFilterRegistration() {
        FilterRegistrationBean<McpGuardFilter> registration =
                new FilterRegistrationBean<>(new McpGuardFilter(properties, objectMapper, gatewayTrust));
        registration.setName("luminaMcpGuardFilter");
        registration.addUrlPatterns(properties.getEndpoint());
        // 排在认证过滤器之后（BaseContext 由它们填充），在所有业务过滤器之后
        registration.setOrder(Ordered.LOWEST_PRECEDENCE);
        return registration;
    }

    @Bean
    public FilterRegistrationBean<McpTransportShieldFilter> luminaMcpShieldFilterRegistration() {
        FilterRegistrationBean<McpTransportShieldFilter> registration =
                new FilterRegistrationBean<>(new McpTransportShieldFilter(objectMapper));
        registration.setName("luminaMcpTransportShieldFilter");
        registration.addUrlPatterns(properties.getEndpoint());
        // 紧贴守卫的外侧：守卫与传输的报文都经它缓冲，只有"序列化的异常"会被改写
        registration.setOrder(Ordered.LOWEST_PRECEDENCE - 1);
        return registration;
    }
}
