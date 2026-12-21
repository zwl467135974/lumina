package io.lumina.gateway.filter;

import io.lumina.common.core.LoginUser;
import io.lumina.common.identity.IdentityCacheKeys;
import io.lumina.common.identity.IdentitySnapshotCodec;
import io.lumina.common.identity.TenantState;
import io.lumina.common.identity.UserIdentitySnapshot;
import io.lumina.common.util.JwtUtil;
import io.lumina.gateway.config.WhitelistConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * JwtAuthenticationGatewayFilterFactory 单元测试
 *
 * <p>除了入站校验，这里重点固定"签名正确但会话已失效"的各种情形：登出、快照缺失、账号停用、
 * 强制下线、租户停用，以及 Redis 不可读时的 fail-closed / fail-open。
 *
 * @author Lumina Team
 * @since 2.0.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class JwtAuthenticationGatewayFilterFactoryTest {

    private static final String TOKEN = "tok";

    @Mock
    private JwtUtil jwtUtil;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private JwtAuthenticationGatewayFilterFactory filterFactory;

    @BeforeEach
    void setUp() {
        WhitelistConfig whitelistConfig = new WhitelistConfig();
        whitelistConfig.setPaths(Arrays.asList("/api/v1/auth/login", "/actuator/**"));
        filterFactory = new JwtAuthenticationGatewayFilterFactory(jwtUtil, whitelistConfig, stringRedisTemplate);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    // ==================== 入站校验 ====================

    @Test
    void whitelistPathBypassAuth() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/auth/login").build());
        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        when(chain.filter(any())).thenReturn(Mono.empty());

        StepVerifier.create(filter().filter(exchange, chain)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void actuatorWildcardBypassAuth() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/actuator/health").build());
        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        when(chain.filter(any())).thenReturn(Mono.empty());

        StepVerifier.create(filter().filter(exchange, chain)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void missingAuthHeaderReturnsUnauthorizedWithErrCode() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/v1/users").build());

        StepVerifier.create(filter().filter(exchange, mock(GatewayFilterChain.class))).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"errCode\":1002");
    }

    @Test
    void invalidAuthSchemeReturnsUnauthorized() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("/api/v1/users").header(HttpHeaders.AUTHORIZATION, "Basic abc123").build());

        StepVerifier.create(filter().filter(exchange, mock(GatewayFilterChain.class))).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void invalidTokenReturnsUnauthorized() {
        when(jwtUtil.validateToken("invalid-token")).thenReturn(false);
        MockServerWebExchange exchange = authenticatedRequest("invalid-token");

        StepVerifier.create(filter().filter(exchange, mock(GatewayFilterChain.class))).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void tokenParseThrowsReturnsUnauthorized() {
        when(jwtUtil.validateToken("corrupt-token")).thenReturn(true);
        when(jwtUtil.parseTokenToLoginUser("corrupt-token")).thenThrow(new RuntimeException("parse error"));
        MockServerWebExchange exchange = authenticatedRequest("corrupt-token");

        StepVerifier.create(filter().filter(exchange, mock(GatewayFilterChain.class))).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void tokenWithoutAUserIdIsRejectedWithoutReadingRedis() {
        LoginUser user = new LoginUser();
        user.setUsername("service");
        user.setToken("no-user");
        givenToken("no-user", user);

        MockServerWebExchange exchange = authenticatedRequest("no-user");
        StepVerifier.create(filter().filter(exchange, mock(GatewayFilterChain.class))).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        verifyNoInteractions(valueOperations);
    }

    @Test
    void clientSuppliedGatewayTokenIsStrippedEvenOnWhitelistedPaths() {
        // 白名单路径不认证：若不剥离，客户端自带令牌头就能冒充"网关转发"直连下游
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest
                .post("/api/v1/auth/login").header("X-Lumina-Gateway-Token", "forged").build());
        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        ArgumentCaptor<ServerWebExchange> downstream = ArgumentCaptor.forClass(ServerWebExchange.class);
        when(chain.filter(downstream.capture())).thenReturn(Mono.empty());

        StepVerifier.create(filter().filter(exchange, chain)).verifyComplete();

        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-Lumina-Gateway-Token")).isNull();
    }

    // ==================== 以身份快照为准 ====================

    @Test
    void validTokenInjectsUserHeadersFromTheSnapshotNotTheJwtClaims() {
        LoginUser user = user(100L, 1L, Instant.now().getEpochSecond());
        user.setRoles(new String[]{"stale:jwt:role"});
        user.setPermissions(new String[]{"stale:jwt:perm"});
        givenToken(TOKEN, user);
        givenRedis(null, snapshot(100L, 1L, 0L, List.of("admin"), List.of("user:read", "user:write")), tenant(true, null));

        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        ArgumentCaptor<ServerWebExchange> downstream = ArgumentCaptor.forClass(ServerWebExchange.class);
        when(chain.filter(downstream.capture())).thenReturn(Mono.empty());
        MockServerWebExchange exchange = authenticatedRequest(TOKEN);

        StepVerifier.create(filter().filter(exchange, chain)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isNull();
        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-User-Id")).isEqualTo("100");
        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-Username")).isEqualTo("user100");
        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-Tenant-Id")).isEqualTo("1");
        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-Roles")).isEqualTo("admin");
        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-Permissions"))
                .isEqualTo("user:read,user:write");
    }

    @Test
    void nullTenantIdDefaultsToZero() {
        LoginUser user = user(1L, null, Instant.now().getEpochSecond());
        givenToken(TOKEN, user);
        givenRedis(null, snapshot(1L, 0L, 0L, List.of("ADMIN"), List.of()), null);

        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        ArgumentCaptor<ServerWebExchange> downstream = ArgumentCaptor.forClass(ServerWebExchange.class);
        when(chain.filter(downstream.capture())).thenReturn(Mono.empty());

        StepVerifier.create(filter().filter(authenticatedRequest(TOKEN), chain)).verifyComplete();

        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-Tenant-Id")).isEqualTo("0");
    }

    @Test
    void redisBackedChecksWorkOnTheGatewayEventLoop() {
        // 真实网关在 reactor-http-nio（非阻塞）线程上执行过滤器；在那里 block() 会被 Reactor 直接拒绝。
        // 旧实现因此每个请求都"黑名单检查失败，降级放行 / 权限快照读取失败，降级 JWT claims"
        LoginUser user = user(100L, 1L, Instant.now().getEpochSecond());
        user.setPermissions(new String[]{"stale:jwt:perm"});
        givenToken(TOKEN, user);
        givenRedis(null, snapshot(100L, 1L, 0L, List.of("admin"), List.of("snapshot:perm")), tenant(true, null));
        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        ArgumentCaptor<ServerWebExchange> downstream = ArgumentCaptor.forClass(ServerWebExchange.class);
        when(chain.filter(downstream.capture())).thenReturn(Mono.empty());

        // parallel 调度器的线程实现了 NonBlocking，与 reactor-http-nio 线程同类
        StepVerifier.create(Mono.defer(() -> filter().filter(authenticatedRequest(TOKEN), chain))
                        .subscribeOn(Schedulers.parallel()))
                .verifyComplete();

        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-Permissions"))
                .as("权限应以 Redis 快照为准，而不是签发 Token 时的 JWT claims")
                .isEqualTo("snapshot:perm");
    }

    @Test
    void readsBlacklistSnapshotAndTenantStateInASingleRoundTrip() {
        givenToken(TOKEN, user(100L, 5L, Instant.now().getEpochSecond()));
        givenRedis(null, snapshot(100L, 5L, 0L, List.of("TENANT_USER"), List.of()), tenant(true, null));
        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        when(chain.filter(any())).thenReturn(Mono.empty());

        StepVerifier.create(filter().filter(authenticatedRequest(TOKEN), chain)).verifyComplete();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> keys = ArgumentCaptor.forClass(List.class);
        verify(valueOperations).multiGet(keys.capture());
        assertThat(keys.getValue()).containsExactly(
                IdentityCacheKeys.tokenBlacklist(TOKEN),
                IdentityCacheKeys.userIdentity(100L),
                IdentityCacheKeys.tenantState(5L));
    }

    // ==================== 会话失效 ====================

    @Test
    void blacklistedTokenIsRejectedBeforeReachingTheChain() {
        givenToken(TOKEN, user(100L, 1L, Instant.now().getEpochSecond()));
        givenRedis("true", snapshot(100L, 1L, 0L, List.of("admin"), List.of()), tenant(true, null));
        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        MockServerWebExchange exchange = authenticatedRequest(TOKEN);

        StepVerifier.create(filter().filter(exchange, chain)).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .as("已登出的 Token 沿用旧错误码 1001")
                .contains("\"errCode\":1001");
        verifyNoInteractions(chain);
    }

    @Test
    void tokenWithoutASnapshotRequiresRelogin() {
        givenToken(TOKEN, user(100L, 1L, Instant.now().getEpochSecond()));
        givenRedis(null, null, tenant(true, null));
        MockServerWebExchange exchange = authenticatedRequest(TOKEN);

        StepVerifier.create(filter().filter(exchange, mock(GatewayFilterChain.class))).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"errCode\":1005");
    }

    @Test
    void disabledAccountIsRejectedWithItsOwnCode() {
        UserIdentitySnapshot disabled = snapshot(100L, 1L, 0L, List.of("admin"), List.of());
        disabled.setEnabled(false);
        givenToken(TOKEN, user(100L, 1L, Instant.now().getEpochSecond()));
        givenRedis(null, disabled, tenant(true, null));
        MockServerWebExchange exchange = authenticatedRequest(TOKEN);

        StepVerifier.create(filter().filter(exchange, mock(GatewayFilterChain.class))).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"errCode\":1006");
    }

    @Test
    void tokenIssuedBeforeAForcedLogoutIsRejected() {
        givenToken(TOKEN, user(100L, 1L, Instant.now().getEpochSecond() - 60));
        givenRedis(null, snapshot(100L, 1L, Instant.now().getEpochSecond() - 30, List.of("admin"), List.of()),
                tenant(true, null));
        MockServerWebExchange exchange = authenticatedRequest(TOKEN);

        StepVerifier.create(filter().filter(exchange, mock(GatewayFilterChain.class))).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"errCode\":1005");
    }

    @Test
    void disabledTenantIsForbiddenEvenThoughTheSessionItselfIsValid() {
        givenToken(TOKEN, user(100L, 5L, Instant.now().getEpochSecond()));
        givenRedis(null, snapshot(100L, 5L, 0L, List.of("admin"), List.of()), tenant(false, null));
        MockServerWebExchange exchange = authenticatedRequest(TOKEN);

        StepVerifier.create(filter().filter(exchange, mock(GatewayFilterChain.class))).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"errCode\":13003");
    }

    @Test
    void aTokenWhoseTenantDiffersFromTheSnapshotIsRejected() {
        givenToken(TOKEN, user(100L, 6L, Instant.now().getEpochSecond()));
        givenRedis(null, snapshot(100L, 5L, 0L, List.of("admin"), List.of()), tenant(true, null));
        MockServerWebExchange exchange = authenticatedRequest(TOKEN);

        StepVerifier.create(filter().filter(exchange, mock(GatewayFilterChain.class))).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    // ==================== Redis 不可读 ====================

    @Test
    void storeDownFailsClosedWith503ByDefault() {
        LoginUser user = user(100L, 1L, Instant.now().getEpochSecond());
        user.setRoles(new String[]{"admin"});
        givenToken(TOKEN, user);
        givenRedisDown();
        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        MockServerWebExchange exchange = authenticatedRequest(TOKEN);

        StepVerifier.create(filter().filter(exchange, chain)).verifyComplete();

        // 无法确认会话是否已被撤销：既不放行，也不报 401（那会把用户踢到登录页）
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("\"errCode\":503");
        verifyNoInteractions(chain);
    }

    @Test
    void storeDownFailsOpenOnlyWhenExplicitlyConfigured() {
        LoginUser user = user(100L, 1L, Instant.now().getEpochSecond());
        user.setRoles(new String[]{"admin"});
        user.setPermissions(new String[]{"jwt:perm"});
        givenToken(TOKEN, user);
        givenRedisDown();
        ReflectionTestUtils.setField(filterFactory, "failMode", "Open");
        GatewayFilterChain chain = mock(GatewayFilterChain.class);
        ArgumentCaptor<ServerWebExchange> downstream = ArgumentCaptor.forClass(ServerWebExchange.class);
        when(chain.filter(downstream.capture())).thenReturn(Mono.empty());

        StepVerifier.create(filter().filter(authenticatedRequest(TOKEN), chain)).verifyComplete();

        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-Roles")).isEqualTo("admin");
        assertThat(downstream.getValue().getRequest().getHeaders().getFirst("X-Permissions")).isEqualTo("jwt:perm");
    }

    @Test
    void aMisspelledFailModeIsTreatedAsClosed() {
        ReflectionTestUtils.setField(filterFactory, "failMode", "maybe");
        assertThat(filterFactory.failClosed()).isTrue();

        ReflectionTestUtils.setField(filterFactory, "failMode", " open ");
        assertThat(filterFactory.failClosed()).isFalse();
    }

    // ==================== helpers ====================

    private GatewayFilter filter() {
        return filterFactory.apply(new JwtAuthenticationGatewayFilterFactory.Config());
    }

    private static MockServerWebExchange authenticatedRequest(String token) {
        return MockServerWebExchange.from(MockServerHttpRequest
                .get("/api/v1/agents").header(HttpHeaders.AUTHORIZATION, "Bearer " + token).build());
    }

    private void givenToken(String token, LoginUser user) {
        when(jwtUtil.validateToken(token)).thenReturn(true);
        when(jwtUtil.parseTokenToLoginUser(token)).thenReturn(user);
    }

    private void givenRedis(String blacklisted, UserIdentitySnapshot snapshot, String tenantJson) {
        // Arrays.asList 允许 null 元素（不存在的键），List.of 不允许
        when(valueOperations.multiGet(anyList())).thenAnswer(invocation -> Arrays.asList(
                blacklisted, snapshot != null ? IdentitySnapshotCodec.write(snapshot) : null, tenantJson));
    }

    private void givenRedisDown() {
        when(valueOperations.multiGet(anyList())).thenThrow(new IllegalStateException("connection refused"));
    }

    private static LoginUser user(long userId, Long tenantId, long issuedAtEpochSecond) {
        LoginUser user = new LoginUser();
        user.setUserId(userId);
        user.setUsername("user" + userId);
        user.setTenantId(tenantId);
        user.setToken(TOKEN);
        user.setLoginTime(issuedAtEpochSecond * 1000);
        return user;
    }

    private static UserIdentitySnapshot snapshot(long userId, long tenantId, long minIat,
                                                 List<String> roles, List<String> permissions) {
        UserIdentitySnapshot snapshot = new UserIdentitySnapshot();
        snapshot.setUserId(userId);
        snapshot.setTenantId(tenantId);
        snapshot.setUsername("user" + userId);
        snapshot.setRoles(new java.util.ArrayList<>(roles));
        snapshot.setPermissions(new java.util.ArrayList<>(permissions));
        snapshot.setEnabled(true);
        snapshot.setMinIat(minIat);
        return snapshot;
    }

    private static String tenant(boolean enabled, Long expireTime) {
        TenantState state = new TenantState();
        state.setTenantId(5L);
        state.setEnabled(enabled);
        state.setExpireTime(expireTime);
        return IdentitySnapshotCodec.write(state);
    }
}
