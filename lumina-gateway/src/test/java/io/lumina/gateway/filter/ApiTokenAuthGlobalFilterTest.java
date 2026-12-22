package io.lumina.gateway.filter;

import io.lumina.gateway.client.ApiTokenUser;
import io.lumina.gateway.client.ApiTokenValidationClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ApiTokenAuthGlobalFilter 单元测试
 *
 * <p>回归：旧实现把 {@code unauthorized(...)} 直接作为 {@code switchIfEmpty} 的参数——它会被立即求值
 * （提前把响应状态置为 401），而且 {@code chain.filter} 正常完成时也不发元素，于是转发成功之后
 * 还会把 "Invalid or expired API key" 的错误体写进响应。有效的 API Token 拿到的是 HTTP 200 + 错误体，
 * 标准 SDK 无法解析。微服务模式的端到端验证里由真实网关暴露出来。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class ApiTokenAuthGlobalFilterTest {

    @Mock
    private ApiTokenValidationClient validationClient;

    @Mock
    private GatewayFilterChain chain;

    private ApiTokenAuthGlobalFilter filter;

    @BeforeEach
    void setUp() {
        filter = new ApiTokenAuthGlobalFilter(validationClient);
    }

    private static MockServerWebExchange openAiRequest(String authorization) {
        MockServerHttpRequest.BaseBuilder<?> request = MockServerHttpRequest.get("/v1/models");
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return MockServerWebExchange.from(request.build());
    }

    private static ApiTokenUser tokenOwner() {
        ApiTokenUser user = new ApiTokenUser();
        user.setUserId(7L);
        user.setUsername("api-user");
        user.setTenantId(3L);
        user.setScopes("agent:execute");
        user.setRoles("API_CLIENT");
        return user;
    }

    @Test
    void validTokenIsForwardedWithIdentityAndNoErrorBody() {
        MockServerWebExchange exchange = openAiRequest("Bearer sk-ok");
        when(validationClient.validate("sk-ok")).thenReturn(Mono.just(tokenOwner()));
        ArgumentCaptor<ServerWebExchange> downstream = ArgumentCaptor.forClass(ServerWebExchange.class);
        when(chain.filter(downstream.capture())).thenReturn(Mono.empty());

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-User-Id")).isEqualTo("7");
        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-Tenant-Id")).isEqualTo("3");
        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-Permissions")).isEqualTo("agent:execute");
        assertThat(exchange.getResponse().getStatusCode()).as("转发成功不能被写成 401").isNull();
        // 旧写法在装配链路时就会执行 unauthorized()：置 401、设置 JSON 头、注册错误体
        assertThat(exchange.getResponse().getHeaders().getContentType()).as("转发成功不能注册错误体").isNull();
    }

    @Test
    void agentCredentialIsForwardedWithAgentIdAndNoUserIdHeader() {
        ApiTokenUser agentPrincipal = new ApiTokenUser();
        agentPrincipal.setUserId(null);
        agentPrincipal.setAgentId(42L);
        agentPrincipal.setUsername("客服助手");
        agentPrincipal.setTenantId(3L);
        agentPrincipal.setScopes("agent:execute");
        agentPrincipal.setRoles("AGENT_CLIENT");
        MockServerWebExchange exchange = openAiRequest("Bearer sk-agent-ok");
        when(validationClient.validate("sk-agent-ok")).thenReturn(Mono.just(agentPrincipal));
        ArgumentCaptor<ServerWebExchange> downstream = ArgumentCaptor.forClass(ServerWebExchange.class);
        when(chain.filter(downstream.capture())).thenReturn(Mono.empty());

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        var headers = downstream.getValue().getRequest().getHeaders();
        assertThat(headers.getFirst("X-Agent-Id")).isEqualTo("42");
        assertThat(headers.getFirst("X-User-Id")).isNull();
        assertThat(headers.getFirst("X-Tenant-Id")).isEqualTo("3");
        assertThat(headers.getFirst("X-Roles")).isEqualTo("AGENT_CLIENT");
        assertThat(headers.getFirst("X-Permissions")).isEqualTo("agent:execute");
    }

    @Test
    void invalidTokenGetsAnOpenAiStyleUnauthorized() {
        MockServerWebExchange exchange = openAiRequest("Bearer sk-bad");
        when(validationClient.validate("sk-bad")).thenReturn(Mono.empty());

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .contains("\"code\":\"invalid_api_key\"")
                .contains("Invalid or expired API key.");
        verify(chain, never()).filter(any());
    }

    @Test
    void missingTokenGetsUnauthorized() {
        MockServerWebExchange exchange = openAiRequest(null);

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("Missing or invalid API key");
        verify(chain, never()).filter(any());
    }

    @Test
    void pathsOutsideTheOpenApiArePassedThroughUntouched() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/agents").build());
        when(chain.filter(exchange)).thenReturn(Mono.empty());

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        verify(chain).filter(exchange);
        verify(validationClient, never()).validate(any());
    }

    // ==================== MCP Server 端点 /mcp ====================

    private static MockServerWebExchange mcpRequest(String path, String authorization) {
        MockServerHttpRequest.BaseBuilder<?> request = MockServerHttpRequest.post(path);
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return MockServerWebExchange.from(request.build());
    }

    @Test
    void openApiPathsCoverOpenAiAndTheMcpServerButNotLookAlikes() {
        assertThat(ApiTokenAuthGlobalFilter.isOpenApiPath("/v1/models")).isTrue();
        assertThat(ApiTokenAuthGlobalFilter.isOpenApiPath("/v1/chat/completions")).isTrue();
        assertThat(ApiTokenAuthGlobalFilter.isOpenApiPath("/mcp")).isTrue();
        assertThat(ApiTokenAuthGlobalFilter.isOpenApiPath("/mcp/")).isTrue();
        // 只是前缀相似的路径不能被当成开放 API（否则会绕过 JWT 认证）
        assertThat(ApiTokenAuthGlobalFilter.isOpenApiPath("/mcpx")).isFalse();
        assertThat(ApiTokenAuthGlobalFilter.isOpenApiPath("/api/v1/mcp/servers")).isFalse();
        assertThat(ApiTokenAuthGlobalFilter.isOpenApiPath("/api/v1/agents")).isFalse();
        assertThat(ApiTokenAuthGlobalFilter.isOpenApiPath("/")).isFalse();
    }

    @Test
    void mcpEndpointIsUnreachableWithoutAnApiKey() {
        MockServerWebExchange exchange = mcpRequest("/mcp", null);

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        // /mcp 在 JWT 白名单里：没有 sk- Token 时既不能匿名通过，也不能拿 JWT 顶替
        verify(chain, never()).filter(any());
        verify(validationClient, never()).validate(any());
    }

    @Test
    void mcpEndpointDoesNotAcceptAJwtInPlaceOfAnApiKey() {
        MockServerWebExchange exchange = mcpRequest("/mcp", "Bearer eyJhbGciOiJIUzI1NiJ9.payload.signature");

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(chain, never()).filter(any());
        verify(validationClient, never()).validate(any());
    }

    @Test
    void mcpEndpointRejectsAnInvalidApiKey() {
        MockServerWebExchange exchange = mcpRequest("/mcp", "Bearer sk-bad");
        when(validationClient.validate("sk-bad")).thenReturn(Mono.empty());

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(chain, never()).filter(any());
    }

    @Test
    void mcpEndpointForwardsAValidatedTokenWithItsScopes() {
        ApiTokenUser owner = tokenOwner();
        owner.setScopes("agent:execute,workflow:execute");
        MockServerWebExchange exchange = mcpRequest("/mcp", "Bearer sk-ok");
        when(validationClient.validate("sk-ok")).thenReturn(Mono.just(owner));
        ArgumentCaptor<ServerWebExchange> downstream = ArgumentCaptor.forClass(ServerWebExchange.class);
        when(chain.filter(downstream.capture())).thenReturn(Mono.empty());

        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();

        // scope 即下游 MCP 工具的权限来源（已在 base 侧收敛到属主权限之内）
        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-Permissions"))
                .isEqualTo("agent:execute,workflow:execute");
        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-User-Id")).isEqualTo("7");
        assertThat(downstream.getValue().getRequest().getURI().getPath()).as("StripPrefix=0，路径原样透传").isEqualTo("/mcp");
    }
}
