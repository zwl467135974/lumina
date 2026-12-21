package io.lumina.framework.web;

import io.lumina.framework.config.PermissionCheckProperties;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.config.annotation.InterceptorRegistration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 身份与权限拦截器的注册范围测试
 *
 * <p>回归 v3.15 之前的两个缺陷：权限拦截器只拦 /api/v1/base/**，agent 模块的注解从未被执行；
 * 身份拦截器只拦 /api/**，/v1/**（OpenAI 兼容、A2A）上的请求从不读取身份头。
 * 这里直接断言注册进去的路径模式与顺序，避免再出现"注解都在、拦截器没覆盖"的情况。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class IdentityInterceptorRegistrarTest {

    private final GatewayTrustInterceptor gatewayTrustInterceptor = mock(GatewayTrustInterceptor.class);

    private final TenantIsolationInterceptor tenantIsolationInterceptor = mock(TenantIsolationInterceptor.class);

    private final PermissionCheckInterceptor permissionCheckInterceptor = mock(PermissionCheckInterceptor.class);

    @SuppressWarnings("unchecked")
    private List<InterceptorRegistration> register(PermissionCheckProperties properties) {
        // InterceptorRegistry 没有公开的读取方法，直接读它的 registrations 字段
        InterceptorRegistry registry = new InterceptorRegistry();
        new IdentityWebAutoConfiguration(gatewayTrustInterceptor, tenantIsolationInterceptor,
                permissionCheckInterceptor, properties)
                .addInterceptors(registry);
        return (List<InterceptorRegistration>) ReflectionTestUtils.getField(registry, "registrations");
    }

    @SuppressWarnings("unchecked")
    private static List<String> includePatterns(InterceptorRegistration registration) {
        return (List<String>) ReflectionTestUtils.getField(registration, "includePatterns");
    }

    @SuppressWarnings("unchecked")
    private static List<String> excludePatterns(InterceptorRegistration registration) {
        return (List<String>) ReflectionTestUtils.getField(registration, "excludePatterns");
    }

    private static int order(InterceptorRegistration registration) {
        return (Integer) ReflectionTestUtils.getField(registration, "order");
    }

    @Test
    void threeInterceptorsRunInTrustIdentityPermissionOrder() {
        List<InterceptorRegistration> registrations = register(new PermissionCheckProperties());

        assertThat(registrations).hasSize(3);
        assertThat(ReflectionTestUtils.getField(registrations.get(0), "interceptor"))
                .isSameAs(gatewayTrustInterceptor);
        assertThat(ReflectionTestUtils.getField(registrations.get(1), "interceptor"))
                .isSameAs(tenantIsolationInterceptor);
        assertThat(ReflectionTestUtils.getField(registrations.get(2), "interceptor"))
                .isSameAs(permissionCheckInterceptor);
        assertThat(registrations).extracting(IdentityInterceptorRegistrarTest::order)
                .containsExactly(0, 1, 2);
    }

    @Test
    void defaultScopeCoversBusinessApiAndOpenProtocolPaths() {
        List<InterceptorRegistration> registrations = register(new PermissionCheckProperties());

        for (InterceptorRegistration registration : registrations) {
            assertThat(includePatterns(registration))
                    .as("三个拦截器都必须覆盖 /api/** 与 /v1/**")
                    .containsExactly("/api/**", "/v1/**");
        }
    }

    @Test
    void baseOnlyScopeRestoresLegacyPermissionPattern() {
        PermissionCheckProperties properties = new PermissionCheckProperties();
        properties.setScope(PermissionCheckProperties.SCOPE_BASE_ONLY);

        List<InterceptorRegistration> registrations = register(properties);

        // 身份与信任来源不随权限范围收缩：/v1/** 无论如何都要读取身份头
        assertThat(includePatterns(registrations.get(0))).containsExactly("/api/**", "/v1/**");
        assertThat(includePatterns(registrations.get(1))).containsExactly("/api/**", "/v1/**");
        assertThat(includePatterns(registrations.get(2))).containsExactly("/api/v1/base/**");
    }

    @Test
    void loginAndActuatorStayExcludedFromPermissionChecks() {
        List<InterceptorRegistration> registrations = register(new PermissionCheckProperties());

        assertThat(excludePatterns(registrations.get(2)))
                .contains("/api/v1/base/auth/login", "/actuator/**");
    }
}
