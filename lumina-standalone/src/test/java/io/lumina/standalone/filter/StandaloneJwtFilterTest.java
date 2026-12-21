package io.lumina.standalone.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.base.api.vo.apitoken.ApiTokenUserVO;
import io.lumina.base.service.ApiTokenService;
import io.lumina.base.service.UserIdentityService;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginUser;
import io.lumina.common.identity.IdentityDecision;
import io.lumina.common.identity.UserIdentitySnapshot;
import io.lumina.common.util.JwtUtil;
import io.lumina.standalone.config.WhitelistConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * StandaloneJwtFilter 单元测试
 *
 * <p>单体模式是仅次于网关的第二条认证入口，之前没有任何测试。这里固定它向下游拦截器交付的身份
 * 完全来自认证结果：客户端伪造的身份头一律被剥离；角色、权限以身份快照为准；会话失效、
 * 存储不可用分别返回 401 / 503，并带上 errCode。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StandaloneJwtFilterTest {

    private static final String TOKEN = "jwt-token";

    @Mock
    private JwtUtil jwtUtil;

    @Mock
    private UserIdentityService userIdentityService;

    @Mock
    private ApiTokenService apiTokenService;

    private WhitelistConfig whitelistConfig;

    @BeforeEach
    void setUp() {
        whitelistConfig = new WhitelistConfig();
        whitelistConfig.setPaths(List.of("/api/v1/base/auth/login", "/actuator/**"));
        when(jwtUtil.validateToken(TOKEN)).thenReturn(true);
        when(jwtUtil.parseTokenToLoginUser(TOKEN)).thenReturn(tokenUser());
    }

    private StandaloneJwtFilter filter(ApiTokenService apiTokenService) {
        return new StandaloneJwtFilter(jwtUtil, whitelistConfig, userIdentityService, new ObjectMapper(),
                apiTokenService);
    }

    @Test
    void aValidSessionInjectsTheIdentityFromTheSnapshot() throws Exception {
        UserIdentitySnapshot identity = new UserIdentitySnapshot();
        identity.setUserId(10L);
        identity.setTenantId(5L);
        identity.setUsername("alice");
        identity.setRoles(List.of("TENANT_ADMIN"));
        identity.setPermissions(List.of("agent:list", "agent:execute"));
        when(userIdentityService.authenticate(any())).thenReturn(IdentityDecision.allowed(identity));
        MockHttpServletRequest request = request("/api/v1/base/users");
        AtomicReference<HttpServletRequest> downstream = new AtomicReference<>();

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter(null).doFilter(request, response, (req, res) -> downstream.set((HttpServletRequest) req));

        assertThat(response.getStatus()).isEqualTo(HttpStatus.OK.value());
        assertThat(downstream.get().getHeader("X-User-Id")).isEqualTo("10");
        assertThat(downstream.get().getHeader("X-Username")).isEqualTo("alice");
        assertThat(downstream.get().getHeader("X-Tenant-Id")).isEqualTo("5");
        assertThat(downstream.get().getHeader("X-Roles")).isEqualTo("TENANT_ADMIN");
        assertThat(downstream.get().getHeader("X-Permissions")).isEqualTo("agent:list,agent:execute");
    }

    @Test
    void theJwtCarryingTheTokenIsHandedToTheIdentityServiceForTheBlacklistCheck() throws Exception {
        when(userIdentityService.authenticate(any())).thenReturn(IdentityDecision.degraded("fail-open"));

        filter(null).doFilter(request("/api/v1/base/users"), new MockHttpServletResponse(), (req, res) -> { });

        ArgumentCaptor<LoginUser> captured = ArgumentCaptor.forClass(LoginUser.class);
        verify(userIdentityService).authenticate(captured.capture());
        assertThat(captured.getValue().getToken()).isEqualTo(TOKEN);
    }

    @Test
    void aDegradedDecisionFallsBackToTheJwtClaims() throws Exception {
        when(userIdentityService.authenticate(any())).thenReturn(IdentityDecision.degraded("fail-open"));
        AtomicReference<HttpServletRequest> downstream = new AtomicReference<>();

        filter(null).doFilter(request("/api/v1/base/users"), new MockHttpServletResponse(),
                (req, res) -> downstream.set((HttpServletRequest) req));

        assertThat(downstream.get().getHeader("X-Roles")).isEqualTo("jwt:role");
        assertThat(downstream.get().getHeader("X-Permissions")).isEqualTo("jwt:perm");
    }

    @Test
    void aRevokedSessionIsRejectedWithItsErrCode() throws Exception {
        when(userIdentityService.authenticate(any()))
                .thenReturn(IdentityDecision.revoked(ErrorCode.SESSION_REVOKED, "会话已被撤销"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = org.mockito.Mockito.mock(FilterChain.class);

        filter(null).doFilter(request("/api/v1/base/users"), response, chain);

        assertThat(response.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        assertThat(response.getContentAsString()).contains("\"errCode\":1005");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void aDisabledTenantIsReportedAsForbidden() throws Exception {
        when(userIdentityService.authenticate(any())).thenReturn(IdentityDecision.revoked(ErrorCode.TENANT_DISABLED, ""));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(null).doFilter(request("/api/v1/base/users"), response, (req, res) -> { });

        assertThat(response.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        assertThat(response.getContentAsString()).contains("\"errCode\":13003");
    }

    @Test
    void anUnavailableStoreYields503InsteadOfKickingTheUserToLogin() throws Exception {
        when(userIdentityService.authenticate(any())).thenReturn(IdentityDecision.unavailable("redis down"));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = org.mockito.Mockito.mock(FilterChain.class);

        filter(null).doFilter(request("/api/v1/base/users"), response, chain);

        assertThat(response.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
        assertThat(response.getContentAsString()).contains("\"errCode\":503");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void missingOrInvalidTokensAreRejectedBeforeTheIdentityService() throws Exception {
        MockHttpServletResponse missing = new MockHttpServletResponse();
        filter(null).doFilter(request("/api/v1/base/users", null), missing, (req, res) -> { });
        assertThat(missing.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        assertThat(missing.getContentAsString()).contains("\"errCode\":1002");

        when(jwtUtil.validateToken("bad")).thenReturn(false);
        MockHttpServletResponse invalid = new MockHttpServletResponse();
        filter(null).doFilter(request("/api/v1/base/users", "Bearer bad"), invalid, (req, res) -> { });
        assertThat(invalid.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());

        verify(userIdentityService, never()).authenticate(any());
    }

    @Test
    void clientSuppliedIdentityHeadersAreStrippedEvenOnWhitelistedPaths() throws Exception {
        MockHttpServletRequest request = request("/api/v1/base/auth/login");
        request.addHeader("X-User-Id", "1");
        request.addHeader("X-Roles", "SUPER_ADMIN");
        request.addHeader("x-permissions", "system:user:delete");
        AtomicReference<HttpServletRequest> downstream = new AtomicReference<>();

        filter(null).doFilter(request, new MockHttpServletResponse(), (req, res) -> downstream.set((HttpServletRequest) req));

        assertThat(downstream.get().getHeader("X-User-Id")).isNull();
        assertThat(downstream.get().getHeader("X-Roles")).isNull();
        assertThat(downstream.get().getHeader("X-Permissions")).isNull();
        assertThat(downstream.get().getHeader("X-Other-Header")).isNull();
        verify(userIdentityService, never()).authenticate(any());
    }

    @Test
    void forgedIdentityHeadersNeverSurviveASuccessfulAuthentication() throws Exception {
        UserIdentitySnapshot identity = new UserIdentitySnapshot();
        identity.setUserId(10L);
        identity.setRoles(List.of("TENANT_USER"));
        when(userIdentityService.authenticate(any())).thenReturn(IdentityDecision.allowed(identity));
        MockHttpServletRequest request = request("/api/v1/base/users");
        request.addHeader("X-Roles", "SUPER_ADMIN");
        request.addHeader("X-Permissions", "system:user:delete");
        AtomicReference<HttpServletRequest> downstream = new AtomicReference<>();

        filter(null).doFilter(request, new MockHttpServletResponse(), (req, res) -> downstream.set((HttpServletRequest) req));

        assertThat(downstream.get().getHeader("X-Roles")).isEqualTo("TENANT_USER");
        assertThat(downstream.get().getHeader("X-Permissions")).isEmpty();
        assertThat(java.util.Collections.list(downstream.get().getHeaders("X-Roles"))).hasSize(1);
    }

    @Test
    void apiTokensAreValidatedByTheApiTokenServiceAndSkipTheSessionCheck() throws Exception {
        ApiTokenUserVO tokenUser = new ApiTokenUserVO();
        tokenUser.setUserId(20L);
        tokenUser.setUsername("api-user");
        tokenUser.setTenantId(5L);
        tokenUser.setRoles("API_CLIENT");
        tokenUser.setScopes("agent:execute");
        when(apiTokenService.validateToken("sk-abc")).thenReturn(tokenUser);
        AtomicReference<HttpServletRequest> downstream = new AtomicReference<>();

        filter(apiTokenService).doFilter(request("/v1/chat/completions", "Bearer sk-abc"), new MockHttpServletResponse(),
                (req, res) -> downstream.set((HttpServletRequest) req));

        assertThat(downstream.get().getHeader("X-User-Id")).isEqualTo("20");
        assertThat(downstream.get().getHeader("X-Roles")).isEqualTo("API_CLIENT");
        assertThat(downstream.get().getHeader("X-Permissions")).isEqualTo("agent:execute");
        verify(userIdentityService, never()).authenticate(any());
    }

    @Test
    void agentCredentialsInjectAgentIdWithoutUserId() throws Exception {
        ApiTokenUserVO tokenUser = new ApiTokenUserVO();
        tokenUser.setAgentId(42L);
        tokenUser.setUsername("客服助手");
        tokenUser.setTenantId(5L);
        tokenUser.setRoles("AGENT_CLIENT");
        tokenUser.setScopes("agent:execute");
        when(apiTokenService.validateToken("sk-agent-abc")).thenReturn(tokenUser);
        AtomicReference<HttpServletRequest> downstream = new AtomicReference<>();

        filter(apiTokenService).doFilter(request("/v1/chat/completions", "Bearer sk-agent-abc"),
                new MockHttpServletResponse(), (req, res) -> downstream.set((HttpServletRequest) req));

        assertThat(downstream.get().getHeader("X-Agent-Id")).isEqualTo("42");
        assertThat(downstream.get().getHeader("X-User-Id")).isNull();
        assertThat(downstream.get().getHeader("X-Tenant-Id")).isEqualTo("5");
        assertThat(downstream.get().getHeader("X-Roles")).isEqualTo("AGENT_CLIENT");
        assertThat(downstream.get().getHeader("X-Permissions")).isEqualTo("agent:execute");
        verify(userIdentityService, never()).authenticate(any());
    }

    @Test
    void anInvalidApiTokenIsRejectedWithoutReachingTheChain() throws Exception {
        // 租户停用、账号停用时 validateToken 返回 null：API Token 路径同样即时失效
        when(apiTokenService.validateToken("sk-revoked")).thenReturn(null);
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = org.mockito.Mockito.mock(FilterChain.class);

        filter(apiTokenService).doFilter(request("/v1/chat/completions", "Bearer sk-revoked"), response, chain);

        assertThat(response.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void apiTokensAreRefusedWhenTheApiTokenServiceIsNotEnabled() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(null).doFilter(request("/v1/chat/completions", "Bearer sk-abc"), response, (req, res) -> { });

        assertThat(response.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
    }

    private static MockHttpServletRequest request(String path) {
        return request(path, "Bearer " + TOKEN);
    }

    private static MockHttpServletRequest request(String path, String authorization) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setRequestURI(path);
        if (authorization != null) {
            request.addHeader(HttpHeaders.AUTHORIZATION, authorization);
        }
        return request;
    }

    private static LoginUser tokenUser() {
        LoginUser user = new LoginUser();
        user.setUserId(10L);
        user.setUsername("alice");
        user.setTenantId(5L);
        user.setRoles(new String[]{"jwt:role"});
        user.setPermissions(new String[]{"jwt:perm"});
        return user;
    }
}
