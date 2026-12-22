package io.lumina.agent.mcp.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.common.core.BaseContext;
import io.lumina.framework.web.GatewayTrustInterceptor;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * McpGuardFilter 单元测试
 *
 * <p>MCP 端点是原生 Servlet，不经过 Spring MVC 拦截器链——网关信任、身份恢复、认证判定全靠这个过滤器。
 * SDK 的 HTTP 传输自身既不认证也不校验 Origin，这里固定住守卫的每一道闸门。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class McpGuardFilterTest {

    private static final String TRUSTED = "trusted";

    @Mock
    private GatewayTrustInterceptor gatewayTrust;

    @Mock
    private FilterChain chain;

    private LuminaMcpServerProperties properties;

    private McpGuardFilter filter;

    @BeforeEach
    void setUp() {
        properties = new LuminaMcpServerProperties();
        filter = new McpGuardFilter(properties, new ObjectMapper(), gatewayTrust);
        when(gatewayTrust.isTrusted(any())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    // ==================== 认证 ====================

    @Test
    void anonymousRequestIsRejectedWithAJsonRpcErrorAndNeverReachesTheTransport() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request("POST", null), response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        assertThat(response.getContentAsString())
                .contains("\"jsonrpc\":\"2.0\"")
                .contains("\"code\":-32001")
                .contains("Bearer <token>");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void agentCredentialIsAnAuthenticatedCaller() throws Exception {
        MockHttpServletRequest request = request("POST", null);
        request.addHeader("X-Agent-Id", "42");
        request.addHeader("X-Tenant-Id", "3");
        request.addHeader("X-Permissions", "agent:execute");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        McpCaller caller = (McpCaller) request.getAttribute(McpGuardFilter.CALLER_ATTRIBUTE);
        assertThat(caller).isNotNull();
        assertThat(caller.agentId()).isEqualTo(42L);
        assertThat(caller.callerAgentId()).as("X-Agent-Id 注入的原始身份，用于最小权限边界").isEqualTo(42L);
        assertThat(caller.userId()).isNull();
        assertThat(caller.tenantId()).isEqualTo(3L);
        assertThat(caller.permissions()).containsExactly("agent:execute");
    }

    @Test
    void authenticatedUserIsHandedToTheTransportAsACallerSnapshot() throws Exception {
        MockHttpServletRequest request = request("POST", "7");
        request.addHeader("X-Roles", "AGENT_USER,API_CLIENT");
        request.addHeader("X-Permissions", "agent:execute,agent:list");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        McpCaller caller = (McpCaller) request.getAttribute(McpGuardFilter.CALLER_ATTRIBUTE);
        assertThat(caller).isNotNull();
        assertThat(caller.userId()).isEqualTo(7L);
        assertThat(caller.tenantId()).isEqualTo(3L);
        assertThat(caller.username()).isEqualTo("user-7");
        assertThat(caller.roles()).containsExactly("AGENT_USER", "API_CLIENT");
        assertThat(caller.permissions()).containsExactly("agent:execute", "agent:list");
        assertThat(caller.agentId()).isNull();
    }

    @Test
    void contextIsClearedAfterTheRequestEvenWhenTheTransportFails() throws Exception {
        doThrow(new RuntimeException("transport boom"))
                .when(chain).doFilter(any(), any());

        try {
            filter.doFilter(request("POST", "7"), new MockHttpServletResponse(), chain);
        } catch (RuntimeException expected) {
            // 传输层异常照常向上抛，这里只关心上下文是否被清理
        }

        assertThat(BaseContext.getUserId()).isNull();
    }

    // ==================== 网关信任 ====================

    @Test
    void forgedIdentityHeadersAreRejectedWhenTheRequestDidNotComeThroughTheGateway() throws Exception {
        // 直连服务端口的人可以随手写 X-User-Id: 1 / X-Roles: SUPER_ADMIN，网关令牌把这个面关上
        MockHttpServletRequest request = request("POST", "1");
        request.addHeader("X-Roles", "SUPER_ADMIN");
        when(gatewayTrust.isTrusted(any())).thenReturn(false);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("not forwarded by the gateway");
        verify(chain, never()).doFilter(any(), any());
        assertThat(request.getAttribute(McpGuardFilter.CALLER_ATTRIBUTE)).isNull();
    }

    // ==================== Origin / Host（DNS rebinding 防线） ====================

    @Test
    void originMustBeWhitelistedWhenPresent() throws Exception {
        properties.setAllowedOrigins(List.of("https://console.example.com"));
        MockHttpServletRequest rejected = request("POST", "7");
        rejected.addHeader("Origin", "https://evil.example.com");
        MockHttpServletResponse rejectedResponse = new MockHttpServletResponse();

        filter.doFilter(rejected, rejectedResponse, chain);

        assertThat(rejectedResponse.getStatus()).isEqualTo(403);
        assertThat(rejectedResponse.getContentAsString()).contains("Origin not allowed");
        verify(chain, never()).doFilter(any(), any());

        MockHttpServletRequest allowed = request("POST", "7");
        allowed.addHeader("Origin", "https://console.example.com");
        MockHttpServletResponse allowedResponse = new MockHttpServletResponse();
        filter.doFilter(allowed, allowedResponse, chain);

        verify(chain).doFilter(allowed, allowedResponse);
    }

    @Test
    void hostMustBeWhitelistedWhenConfigured() throws Exception {
        properties.setAllowedHosts(List.of("lumina.example.com"));
        MockHttpServletRequest rejected = request("POST", "7");
        rejected.addHeader("Host", "127.0.0.1:8080");
        MockHttpServletResponse rejectedResponse = new MockHttpServletResponse();

        filter.doFilter(rejected, rejectedResponse, chain);

        assertThat(rejectedResponse.getStatus()).isEqualTo(403);
        assertThat(rejectedResponse.getContentAsString()).contains("Host not allowed");
        verify(chain, never()).doFilter(any(), any());

        // 未配置 allowedHosts 时不校验（默认行为）
        properties.setAllowedHosts(List.of());
        MockHttpServletRequest anyHost = request("POST", "7");
        anyHost.addHeader("Host", "anything");
        MockHttpServletResponse anyHostResponse = new MockHttpServletResponse();
        filter.doFilter(anyHost, anyHostResponse, chain);

        verify(chain).doFilter(anyHost, anyHostResponse);
    }

    // ==================== 方法 ====================

    @Test
    void crossOriginPreflightAndUnsupportedMethodsGet405() throws Exception {
        for (String method : List.of("OPTIONS", "PUT", "PATCH")) {
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilter(request(method, "7"), response, chain);

            assertThat(response.getStatus()).as(method).isEqualTo(405);
            assertThat(response.getHeader("Allow")).as(method).isEqualTo("POST, GET, DELETE");
        }
        verify(chain, never()).doFilter(any(), any());
    }

    private static MockHttpServletRequest request(String method, String userId) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/mcp");
        if (userId != null) {
            request.addHeader("X-User-Id", userId);
            request.addHeader("X-Username", "user-" + userId);
            request.addHeader("X-Tenant-Id", "3");
        }
        return request;
    }
}
