package io.lumina.agent.mcp.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * MCP 传输层的响应护栏：SDK 在协议错误时把异常对象整个序列化给客户端，这里换成规范的 JSON-RPC 错误
 *
 * <p>SDK 0.17.0 的无状态传输遇到处理失败时，以 HTTP 500 返回 {@code McpError} 的 JSON——
 * 连同 {@code stackTrace}（类名、文件、行号）一起下发；消息格式错误、缺 Accept 头时同样如此（400）。
 * 对未声明能力的方法（如 {@code resources/list}）也是这条路径，而不是 JSON-RPC 的 -32601。
 *
 * <p>本过滤器包在传输 Servlet 外面缓冲响应，只改写"序列化的 Java 异常"这一种报文：
 * <ul>
 *   <li>未支持的方法 → HTTP 200 + JSON-RPC {@code -32601 Method not found}（协议内的正常应答）</li>
 *   <li>其它服务端失败 → HTTP 500 + {@code -32603 Internal error}，只带一个可用于查日志的 reference</li>
 *   <li>请求格式问题 → 保留原状态码（4xx）+ {@code -32600}，保留 SDK 的说明文字（不含内部信息）</li>
 * </ul>
 * 正常响应原样透传。无状态端点的响应是一次性 JSON（或单条 SSE 事件），不需要流式转发。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@RequiredArgsConstructor
public class McpTransportShieldFilter implements Filter {

    private static final String MISSING_HANDLER = "Missing handler for request type";

    private final ObjectMapper objectMapper;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletResponse resp = (HttpServletResponse) response;
        ContentCachingResponseWrapper buffer = new ContentCachingResponseWrapper(resp);
        try {
            chain.doFilter(request, buffer);
            JsonNode serializedError = serializedJavaError(buffer);
            if (serializedError != null) {
                rewrite(buffer, serializedError);
            }
        } finally {
            // 链路抛异常时已缓冲的内容仍要交还给客户端（例如认证过滤器写下的 401 报文）
            buffer.copyBodyToResponse();
        }
    }

    /**
     * 响应是否是 SDK 直接序列化的异常对象（带 stackTrace 的 JSON）；不是返回 null
     */
    private JsonNode serializedJavaError(ContentCachingResponseWrapper buffer) throws IOException {
        if (buffer.getStatus() < 400 || buffer.getContentType() == null || !buffer.getContentType().contains("json")) {
            return null;
        }
        byte[] content = buffer.getContentAsByteArray();
        if (content.length == 0) {
            return null;
        }
        JsonNode body = objectMapper.readTree(new String(content, StandardCharsets.UTF_8));
        return body != null && body.has("stackTrace") ? body : null;
    }

    private void rewrite(ContentCachingResponseWrapper buffer, JsonNode serializedError) throws IOException {
        String message = serializedError.path("message").asText("Transport error");
        ObjectNode body = objectMapper.createObjectNode();
        body.put("jsonrpc", "2.0");
        // 解析失败时拿不到请求 id：按 JSON-RPC 规范置 null
        body.putNull("id");
        ObjectNode error = body.putObject("error");

        int status;
        if (message.contains(MISSING_HANDLER)) {
            // 服务端没有声明该能力：这是"方法不存在"的协议内应答，不是服务器故障
            status = HttpServletResponse.SC_OK;
            error.put("code", -32601).put("message", "Method not found: " + methodOf(message));
        } else if (buffer.getStatus() >= 500) {
            String reference = UUID.randomUUID().toString().substring(0, 8);
            log.error("MCP 传输处理失败: reference={}, message={}", reference, message);
            status = HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
            error.put("code", -32603)
                    .put("message", "Internal error (reference " + reference + "). See the Lumina server logs.");
        } else {
            status = buffer.getStatus();
            error.put("code", -32600).put("message", message);
        }

        buffer.resetBuffer();
        buffer.setStatus(status);
        buffer.setContentType("application/json");
        buffer.setCharacterEncoding(StandardCharsets.UTF_8.name());
        buffer.getWriter().write(body.toString());
    }

    /** 从 SDK 的说明文字里取出方法名：{@code Missing handler for request type: resources/list} */
    private static String methodOf(String message) {
        return message.substring(message.indexOf(MISSING_HANDLER) + MISSING_HANDLER.length())
                .replaceFirst("^[^A-Za-z]+", "").trim();
    }
}
