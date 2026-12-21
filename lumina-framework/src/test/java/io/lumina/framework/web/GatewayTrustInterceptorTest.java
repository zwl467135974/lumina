package io.lumina.framework.web;

import io.lumina.common.core.BaseContext;
import io.lumina.framework.config.GatewayTrustProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关信任拦截器单元测试
 *
 * <p>身份头可以伪造，所以配置了内部令牌的服务只接受带正确令牌的请求；轮转期旧令牌同样接受。
 * 令牌默认必须配置（未配置时启动失败，见 GatewayTrustPropertiesTest）；这里手工构造配置对象，
 * 所以能单独验证"显式关闭校验后原样放行"这条分支。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class GatewayTrustInterceptorTest {

    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/agents");

    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @AfterEach
    void clearContext() {
        BaseContext.clear();
    }

    private GatewayTrustInterceptor interceptor(String configuredToken) {
        GatewayTrustProperties properties = new GatewayTrustProperties();
        properties.setToken(configuredToken);
        return new GatewayTrustInterceptor(properties);
    }

    @Test
    void withoutConfiguredTokenEveryRequestPasses() throws Exception {
        request.addHeader("X-User-Id", "1");

        assertThat(interceptor("").preHandle(request, response, new Object())).isTrue();
        assertThat(interceptor("   ").preHandle(request, response, new Object())).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void requestCarryingTheGatewayTokenPasses() throws Exception {
        request.addHeader(GatewayTrustInterceptor.GATEWAY_TOKEN_HEADER, "s3cret");

        assertThat(interceptor("s3cret").preHandle(request, response, new Object())).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void forgedIdentityHeadersWithoutTheGatewayTokenAreRejected() throws Exception {
        // 直连服务端口、自称超级管理员：没有令牌就是 401
        request.addHeader("X-User-Id", "1");
        request.addHeader("X-Roles", "SUPER_ADMIN");

        assertThat(interceptor("s3cret").preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("\"code\":401");
    }

    @Test
    void wrongTokenIsRejected() throws Exception {
        request.addHeader(GatewayTrustInterceptor.GATEWAY_TOKEN_HEADER, "s3cret-typo");

        assertThat(interceptor("s3cret").preHandle(request, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void previousTokenIsStillAcceptedDuringRotation() throws Exception {
        // 轮转期：网关可能还在下发旧令牌，服务端两个都接受；已退役的令牌不行
        GatewayTrustProperties properties = new GatewayTrustProperties();
        properties.setToken("new-token-0000000000000000000000000000000000000000");
        properties.setPreviousTokens(java.util.List.of("old-token-0000000000000000000000000000000000000000"));
        GatewayTrustInterceptor rotating = new GatewayTrustInterceptor(properties);

        request.addHeader(GatewayTrustInterceptor.GATEWAY_TOKEN_HEADER,
                "old-token-0000000000000000000000000000000000000000");
        assertThat(rotating.preHandle(request, response, new Object())).isTrue();

        MockHttpServletRequest withNew = new MockHttpServletRequest("GET", "/api/v1/agents");
        withNew.addHeader(GatewayTrustInterceptor.GATEWAY_TOKEN_HEADER,
                "new-token-0000000000000000000000000000000000000000");
        assertThat(rotating.preHandle(withNew, response, new Object())).isTrue();

        MockHttpServletRequest withRetired = new MockHttpServletRequest("GET", "/api/v1/agents");
        withRetired.addHeader(GatewayTrustInterceptor.GATEWAY_TOKEN_HEADER,
                "retired-token-00000000000000000000000000000000000000000");
        assertThat(rotating.preHandle(withRetired, response, new Object())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }
}
