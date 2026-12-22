package io.lumina.agent.mcp.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.lumina.agent.domain.model.Agent;
import io.lumina.agent.mcp.server.tool.ExecuteAgentTool;
import io.lumina.agent.mcp.server.tool.ListAgentsTool;
import io.lumina.agent.mcp.server.tool.ListSkillsTool;
import io.lumina.agent.mcp.server.tool.ListWorkflowsTool;
import io.lumina.agent.mcp.server.tool.RunWorkflowTool;
import io.lumina.agent.mcp.server.tool.SearchKnowledgeTool;
import io.lumina.agent.service.AgentService;
import io.lumina.agent.service.KnowledgeService;
import io.lumina.agent.service.SkillService;
import io.lumina.agent.service.WorkflowService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.PageResult;
import io.lumina.framework.web.GatewayTrustInterceptor;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStatelessServerTransport;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletConfig;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MCP 端点的协议级测试：响应护栏 → 守卫 → SDK 传输 Servlet → 工具目录，按 JSON-RPC 报文进出
 *
 * <p>装配直接复用 {@link McpServerConfig} 的 Bean 方法，保证测试里跑的就是线上那套接线。
 * 认证由过滤器链完成，这里用网关注入的身份头模拟已认证的调用方。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class McpServerProtocolTest {

    private static final String PROTOCOL_VERSION = "2025-06-18";

    @Mock
    private GatewayTrustInterceptor gatewayTrust;

    @Mock
    private AgentService agentService;

    @Mock
    private WorkflowService workflowService;

    @Mock
    private KnowledgeService knowledgeService;

    @Mock
    private SkillService skillService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private HttpServletStatelessServerTransport transport;

    private McpStatelessSyncServer server;

    /** 与 McpServerConfig 注册的顺序一致：护栏在最外，守卫其次，最后是传输 Servlet */
    private FilterChain endpoint;

    @BeforeEach
    void setUp() throws Exception {
        when(gatewayTrust.isTrusted(any())).thenReturn(true);
        LuminaMcpServerProperties properties = new LuminaMcpServerProperties();
        McpToolCatalog catalog = new McpToolCatalog(List.of(
                new ExecuteAgentTool(agentService), new ListAgentsTool(agentService),
                new ListWorkflowsTool(workflowService), new RunWorkflowTool(workflowService),
                new SearchKnowledgeTool(knowledgeService), new ListSkillsTool(skillService)),
                objectMapper, mock(ApplicationEventPublisher.class));
        McpServerConfig config = new McpServerConfig(properties, catalog, objectMapper, gatewayTrust);
        transport = config.luminaMcpTransport();
        transport.init(new MockServletConfig());
        server = config.luminaMcpServer(transport);
        Filter guard = new McpGuardFilter(properties, objectMapper, gatewayTrust);
        Filter shield = new McpTransportShieldFilter(objectMapper);
        FilterChain transportServlet = (req, res) -> transport.service((HttpServletRequest) req,
                (HttpServletResponse) res);
        FilterChain guarded = (req, res) -> guard.doFilter(req, res, transportServlet);
        endpoint = (req, res) -> shield.doFilter(req, res, guarded);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
        server.close();
    }

    @Test
    void initializeReturnsTheServerInfoAndTheToolsCapability() throws Exception {
        JsonNode reply = rpc("initialize", Map.of("protocolVersion", PROTOCOL_VERSION, "capabilities", Map.of(),
                "clientInfo", Map.of("name", "smoke", "version", "1.0")), 1, user(7L, "agent:list"));

        assertThat(reply.path("id").asInt()).isEqualTo(1);
        assertThat(reply.path("result").path("protocolVersion").asText()).isNotBlank();
        assertThat(reply.path("result").path("serverInfo").path("name").asText()).isEqualTo("lumina");
        assertThat(reply.path("result").path("capabilities").has("tools")).isTrue();
        assertThat(reply.path("result").path("instructions").asText()).contains("lumina_list_agents");
    }

    @Test
    void toolsListCarriesTheWholeCatalogWithHintsAndClosedSchemas() throws Exception {
        JsonNode tools = rpc("tools/list", Map.of(), 2, user(7L, "agent:list")).path("result").path("tools");

        List<String> names = new ArrayList<>();
        tools.forEach(tool -> names.add(tool.path("name").asText()));
        assertThat(tools).hasSize(6);
        assertThat(names).containsExactly("lumina_execute_agent", "lumina_list_agents", "lumina_list_skills",
                "lumina_list_workflows", "lumina_run_workflow", "lumina_search_knowledge");
        JsonNode runWorkflow = named(tools, "lumina_run_workflow");
        assertThat(runWorkflow.path("annotations").path("destructiveHint").asBoolean()).isTrue();
        assertThat(runWorkflow.path("annotations").path("readOnlyHint").asBoolean()).isFalse();
        assertThat(runWorkflow.path("inputSchema").path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(runWorkflow.path("inputSchema").path("required")).extracting(JsonNode::asText)
                .containsExactly("workflowId");
        JsonNode execute = named(tools, "lumina_execute_agent");
        assertThat(execute.path("inputSchema").path("properties").path("sessionMode").path("enum"))
                .extracting(JsonNode::asText).containsExactly("PLAN", "BUILD");
    }

    @Test
    void callToolRunsUnderTheCallersIdentity() throws Exception {
        Agent agent = new Agent();
        agent.setAgentId(1L);
        agent.setAgentName("周报助手");
        agent.setAgentType("REACT");
        agent.setStatus(1);
        Map<String, Object> seen = new HashMap<>();
        when(agentService.pageAgents(null, null, 1, 100)).thenAnswer(invocation -> {
            seen.put("userId", BaseContext.getUserId());
            seen.put("tenantId", BaseContext.getTenantId());
            return PageResult.of(List.of(agent), 1L, 1, 100);
        });

        JsonNode result = callTool("lumina_list_agents", Map.of(), user(7L, "agent:list")).path("result");

        assertThat(result.path("isError").asBoolean(false)).isFalse();
        JsonNode payload = objectMapper.readTree(result.path("content").get(0).path("text").asText());
        assertThat(payload.path("total").asInt()).isEqualTo(1);
        assertThat(payload.path("agents").get(0).path("name").asText()).isEqualTo("周报助手");
        // 租户隔离与权限判定依赖的是请求线程上的 BaseContext：工具执行时必须已经是调用方的身份
        assertThat(seen).containsEntry("userId", 7L).containsEntry("tenantId", 3L);
    }

    @Test
    void aCallerWithoutThePermissionGetsAnErrorResultNotAnHttpError() throws Exception {
        JsonNode reply = callTool("lumina_execute_agent", Map.of("agentId", 1, "task", "hi"), user(7L, "agent:list"));

        assertThat(reply.path("error").isMissingNode()).as("权限不足是协议内的工具错误，不是传输层错误").isTrue();
        assertThat(reply.path("result").path("isError").asBoolean()).isTrue();
        assertThat(reply.path("result").path("content").get(0).path("text").asText())
                .contains("Permission denied").contains("agent:execute");
        verify(agentService, never()).executeAgentForResult(any(), any(), any(), any());
    }

    @Test
    void argumentsAreCheckedAgainstTheDeclaredSchemaBeforeTheToolRuns() throws Exception {
        // SDK 不在服务端按 inputSchema 校验实参：未声明的参数、缺失的必填参数都由工具目录拦下
        JsonNode unknown = callTool("lumina_run_workflow", Map.of("workflowId", 9, "surprise", true),
                user(7L, "workflow:execute"));
        assertThat(unknown.path("result").path("isError").asBoolean()).isTrue();
        assertThat(unknown.path("result").path("content").get(0).path("text").asText())
                .contains("Unknown argument(s)").contains("surprise");

        JsonNode missing = callTool("lumina_run_workflow", Map.of("inputs", Map.of()), user(7L, "workflow:execute"));
        assertThat(missing.path("result").path("content").get(0).path("text").asText())
                .contains("Missing required argument(s): workflowId");

        verify(workflowService, never()).execute(any(), any());
    }

    @Test
    void anonymousCallsAreRejectedBeforeReachingTheTransport() throws Exception {
        ObjectNode request = objectMapper.createObjectNode().put("jsonrpc", "2.0").put("id", 1).put("method", "initialize");
        MockHttpServletResponse response = raw(request.toString(), Map.of());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8))
                .path("error").path("code").asInt()).isEqualTo(-32001);
    }

    @Test
    void unsupportedMethodsGetAMethodNotFoundErrorInsteadOfAStackTrace() throws Exception {
        // 回归：SDK 对没有处理器的方法返回 HTTP 500，并把异常对象连同堆栈序列化给客户端
        MockHttpServletResponse response = raw(requestBody("resources/list", Map.of(), 3), user(7L, "agent:list"));

        assertThat(response.getStatus()).isEqualTo(200);
        String body = bodyOf(response);
        assertThat(body).doesNotContain("stackTrace").doesNotContain("classLoaderName");
        JsonNode reply = objectMapper.readTree(body);
        assertThat(reply.path("id").isNull()).as("护栏拿不到请求 id，按 JSON-RPC 规范置 null").isTrue();
        assertThat(reply.path("error").path("code").asInt()).isEqualTo(-32601);
        assertThat(reply.path("error").path("message").asText()).isEqualTo("Method not found: resources/list");
    }

    @Test
    void malformedRequestsAreAnsweredWithoutLeakingInternals() throws Exception {
        // 畸形 JSON：400 + 规范的 JSON-RPC 错误，不带堆栈
        MockHttpServletResponse broken = raw("{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":", user(7L, "agent:list"));
        assertThat(broken.getStatus()).isEqualTo(400);
        JsonNode reply = objectMapper.readTree(bodyOf(broken));
        assertThat(reply.toString()).doesNotContain("stackTrace");
        assertThat(reply.path("error").path("code").asInt()).isEqualTo(-32600);

        // 缺少 Accept 头：SDK 以 400 说明原因，护栏只保留说明文字
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
        user(7L, "agent:list").forEach(request::addHeader);
        request.setContentType("application/json");
        request.setContent(requestBody("tools/list", Map.of(), 5).getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse noAccept = dispatch(request);
        assertThat(noAccept.getStatus()).isEqualTo(400);
        assertThat(objectMapper.readTree(bodyOf(noAccept)).path("error").path("message").asText())
                .contains("Accept header");
    }

    @Test
    void theStatelessEndpointRefusesTheServerInitiatedEventStream() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/mcp");
        user(7L, "agent:list").forEach(request::addHeader);
        request.addHeader("Accept", "text/event-stream");
        request.addHeader("MCP-Protocol-Version", PROTOCOL_VERSION);

        assertThat(dispatch(request).getStatus()).isEqualTo(405);
    }

    @Test
    void notificationsAreAcceptedWithNoContent() throws Exception {
        MockHttpServletResponse response = raw(requestBody("notifications/initialized", Map.of(), null),
                user(7L, "agent:list"));

        assertThat(response.getStatus()).isEqualTo(202);
    }

    // ==================== 辅助 ====================

    private JsonNode callTool(String name, Map<String, Object> arguments, Map<String, String> identity)
            throws Exception {
        return rpc("tools/call", Map.of("name", name, "arguments", arguments), 10, identity);
    }

    private JsonNode rpc(String method, Object params, Integer id, Map<String, String> identity) throws Exception {
        MockHttpServletResponse response = raw(requestBody(method, params, id), identity);
        assertThat(response.getStatus()).as("content=%s", response.getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo(200);
        JsonNode reply = objectMapper.readTree(bodyOf(response));
        assertThat(reply.path("jsonrpc").asText()).isEqualTo("2.0");
        assertThat(reply.path("id").asInt()).isEqualTo(id);
        return reply;
    }

    private String requestBody(String method, Object params, Integer id) {
        ObjectNode request = objectMapper.createObjectNode().put("jsonrpc", "2.0");
        if (id != null) {
            request.put("id", id);
        }
        request.put("method", method);
        request.set("params", objectMapper.valueToTree(params));
        return request.toString();
    }

    /** 以 MCP 客户端的请求形状（Accept 同时带 JSON 与 SSE、带协议版本头）直接打到过滤器链 */
    private MockHttpServletResponse raw(String body, Map<String, String> identity) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
        identity.forEach(request::addHeader);
        request.setContentType("application/json");
        request.setCharacterEncoding(StandardCharsets.UTF_8.name());
        request.addHeader("Accept", "application/json, text/event-stream");
        request.addHeader("MCP-Protocol-Version", PROTOCOL_VERSION);
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return dispatch(request);
    }

    private MockHttpServletResponse dispatch(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        endpoint.doFilter(request, response);
        return response;
    }

    /** SDK 可能以 JSON 或 SSE（data: 行）回应 POST，两种都取最后一条 data */
    private String bodyOf(MockHttpServletResponse response) throws Exception {
        String content = response.getContentAsString(StandardCharsets.UTF_8);
        if (response.getContentType() == null || !response.getContentType().contains("text/event-stream")) {
            return content;
        }
        String data = null;
        for (String line : content.split("\n")) {
            if (line.startsWith("data:")) {
                data = line.substring(5).trim();
            }
        }
        return data;
    }

    private static Map<String, String> user(long userId, String permissions) {
        return Map.of("X-User-Id", String.valueOf(userId), "X-Username", "user-" + userId,
                "X-Tenant-Id", "3", "X-Roles", "AGENT_USER", "X-Permissions", permissions);
    }

    private static JsonNode named(JsonNode tools, String name) {
        for (JsonNode tool : tools) {
            if (name.equals(tool.path("name").asText())) {
                return tool;
            }
        }
        throw new AssertionError("tools/list 里没有 " + name);
    }
}
