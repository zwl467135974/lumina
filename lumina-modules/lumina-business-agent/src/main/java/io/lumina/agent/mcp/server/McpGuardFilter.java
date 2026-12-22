package io.lumina.agent.mcp.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lumina.common.core.BaseContext;
import io.lumina.framework.web.GatewayTrustInterceptor;
import io.lumina.framework.web.TenantIsolationInterceptor;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.util.Set;

/**
 * MCP 端点的前置守卫
 *
 * <p>SDK 的 HTTP 传输默认不认证、也不校验 Origin（官方文档明示的 DNS rebinding 风险）。本过滤器挂在 MCP 端点的
 * Servlet 之前，在请求进入传输前完成：
 * <ol>
 *   <li>Origin 校验：带 {@code Origin} 的请求必须命中白名单（MCP 客户端不是浏览器，正常不带）</li>
 *   <li>Host 校验：配置了 allowedHosts 时，{@code Host} 头必须命中</li>
 *   <li>信任与认证：原生 Servlet 不经过 Spring MVC 拦截器链，这里复用同一套判定——
 *       微服务模式要求请求经网关转发（{@link GatewayTrustInterceptor#isTrusted}），再由身份头恢复上下文
 *       （{@link TenantIsolationInterceptor#populateContext}）；单体模式由 {@code StandaloneJwtFilter}
 *       校验 JWT / {@code sk-} Token 后写入同样的身份头</li>
 * </ol>
 * 无状态端点每个请求都重新认证，不依赖会话；工具级权限在 {@link McpToolCatalog} 里按主体校验。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@RequiredArgsConstructor
public class McpGuardFilter implements Filter {

    /** 调用方主体快照的请求属性键（由 contextExtractor 读取放进 McpTransportContext） */
    public static final String CALLER_ATTRIBUTE = McpGuardFilter.class.getName() + ".caller";

    private static final Set<String> METHODS = Set.of("POST", "GET", "DELETE", "OPTIONS");

    private final LuminaMcpServerProperties properties;

    private final ObjectMapper objectMapper;

    private final GatewayTrustInterceptor gatewayTrust;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest req = (HttpServletRequest) request;
        HttpServletResponse resp = (HttpServletResponse) response;
        String method = req.getMethod();

        if ("OPTIONS".equals(method) || !METHODS.contains(method)) {
            // 不提供跨域预检：浏览器来源需显式加入 allowedOrigins，且 MCP 客户端不应走浏览器跨域
            resp.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            resp.setHeader("Allow", "POST, GET, DELETE");
            return;
        }
        if (!originAllowed(req)) {
            log.warn("MCP 端点拒绝不在白名单的 Origin: origin={}, path={}", req.getHeader("Origin"), req.getRequestURI());
            reject(resp, HttpServletResponse.SC_FORBIDDEN, -32002, "Origin not allowed");
            return;
        }
        if (!hostAllowed(req)) {
            log.warn("MCP 端点拒绝不在白名单的 Host: host={}", req.getHeader("Host"));
            reject(resp, HttpServletResponse.SC_FORBIDDEN, -32002, "Host not allowed");
            return;
        }
        if (!gatewayTrust.isTrusted(req)) {
            log.warn("MCP 端点拒绝未经网关转发的请求: remote={}", req.getRemoteAddr());
            reject(resp, HttpServletResponse.SC_UNAUTHORIZED, -32001, "Request was not forwarded by the gateway");
            return;
        }
        try {
            TenantIsolationInterceptor.populateContext(req);
            McpCaller caller = McpCaller.current();
            if (caller == null) {
                reject(resp, HttpServletResponse.SC_UNAUTHORIZED, -32001,
                        "Unauthorized: the MCP endpoint requires 'Authorization: Bearer <token>'");
                return;
            }
            req.setAttribute(CALLER_ATTRIBUTE, caller);
            chain.doFilter(req, resp);
        } finally {
            BaseContext.clear();
        }
    }

    private boolean originAllowed(HttpServletRequest req) {
        String origin = req.getHeader("Origin");
        return origin == null || properties.getAllowedOrigins().contains(origin);
    }

    private boolean hostAllowed(HttpServletRequest req) {
        return properties.getAllowedHosts().isEmpty() || properties.getAllowedHosts().contains(req.getHeader("Host"));
    }

    /**
     * 以 JSON-RPC 错误对象返回（MCP 客户端按 HTTP 状态码识别认证/授权失败）
     */
    private void reject(HttpServletResponse resp, int status, int code, String message) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json");
        resp.setCharacterEncoding("UTF-8");
        if (status == HttpServletResponse.SC_UNAUTHORIZED) {
            resp.setHeader("WWW-Authenticate", "Bearer");
        }
        // putObject 返回的是子节点：链式写下去只会序列化 error 对象本身，必须持有根节点再输出
        ObjectNode body = objectMapper.createObjectNode();
        body.put("jsonrpc", "2.0");
        body.putNull("id");
        ObjectNode error = body.putObject("error");
        error.put("code", code);
        error.put("message", message);
        resp.getWriter().write(body.toString());
        resp.getWriter().flush();
    }
}
