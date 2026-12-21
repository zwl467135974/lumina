package io.lumina.gateway.filter;

import io.lumina.gateway.client.ApiTokenValidationClient;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * GatewayTokenGlobalFilter 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class GatewayTokenGlobalFilterTest {

    private static final String TOKEN_HEADER = "X-Lumina-Gateway-Token";

    private static final String STRONG = "0123456789abcdef0123456789abcdef0123456789abcdef";

    private final GatewayTokenGlobalFilter filter = new GatewayTokenGlobalFilter();

    private final GatewayFilterChain chain = mock(GatewayFilterChain.class);

    private MockServerWebExchange exchange() {
        return MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/agents").build());
    }

    @Test
    void withoutConfiguredTokenTheRequestIsPassedUntouched() {
        ReflectionTestUtils.setField(filter, "gatewayToken", "");
        MockServerWebExchange exchange = exchange();
        when(chain.filter(exchange)).thenReturn(Mono.empty());

        filter.filter(exchange, chain).block();

        verify(chain).filter(exchange);
    }

    @Test
    void configuredTokenIsAttachedForDownstreamServices() {
        ReflectionTestUtils.setField(filter, "gatewayToken", "s3cret");
        MockServerWebExchange exchange = exchange();
        when(chain.filter(any())).thenReturn(Mono.empty());

        filter.filter(exchange, chain).block();

        verify(chain).filter(argThat(downstream ->
                "s3cret".equals(downstream.getRequest().getHeaders().getFirst(TOKEN_HEADER))));
    }

    @Test
    void blankTokenIsTreatedAsNotConfigured() {
        ReflectionTestUtils.setField(filter, "gatewayToken", "   ");
        MockServerWebExchange exchange = exchange();
        when(chain.filter(exchange)).thenReturn(Mono.empty());

        filter.filter(exchange, chain).block();

        assertThat(exchange.getRequest().getHeaders().getFirst(TOKEN_HEADER)).isNull();
        verify(chain).filter(exchange);
    }

    @Test
    void runsAfterTheJwtAndApiTokenFilters() {
        // JWT 过滤器 order=1 负责剥离客户端自带的令牌头；本过滤器必须排在它之后，否则会被剥掉
        assertThat(filter.getOrder()).isGreaterThan(1);
        assertThat(filter.getOrder()).isGreaterThan(new ApiTokenAuthGlobalFilter(mock(ApiTokenValidationClient.class)).getOrder());
    }

    @Test
    void startupRefusesToRunWithoutATokenUnlessExplicitlyAllowed() {
        // 网关不配令牌时，它转发的每个请求都会被业务服务拒绝；默认直接拒绝启动
        GatewayTokenGlobalFilter bare = new GatewayTokenGlobalFilter();
        ReflectionTestUtils.setField(bare, "gatewayToken", "   ");
        assertThatThrownBy(bare::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("LUMINA_GATEWAY_TOKEN");

        ReflectionTestUtils.setField(bare, "required", false);
        assertThatCode(bare::validate).doesNotThrowAnyException();

        GatewayTokenGlobalFilter configured = new GatewayTokenGlobalFilter();
        ReflectionTestUtils.setField(configured, "gatewayToken", STRONG);
        assertThatCode(configured::validate).doesNotThrowAnyException();
    }
}
