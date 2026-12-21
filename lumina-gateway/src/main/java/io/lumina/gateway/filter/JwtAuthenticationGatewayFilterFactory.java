package io.lumina.gateway.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.common.constant.Constants;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginUser;
import io.lumina.common.core.R;
import io.lumina.common.identity.IdentityCacheKeys;
import io.lumina.common.identity.IdentityDecision;
import io.lumina.common.identity.IdentityRevocationPolicy;
import io.lumina.common.util.JwtUtil;
import io.lumina.gateway.config.WhitelistConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

/**
 * JWT 认证过滤器
 *
 * <p>在 Gateway 中验证 JWT Token。类名必须以 GatewayFilterFactory 结尾，Spring Cloud Gateway
 * 才能通过 application.yml 中 {@code name: JwtAuthentication} 找到本类。
 *
 * <p>签名与有效期通过后还要确认会话仍然有效：一次 Redis 往返取齐黑名单、身份快照、租户状态，
 * 交给 {@link IdentityRevocationPolicy} 判定（与单体过滤器共用同一段规则）。下发给业务服务的
 * 角色、权限以身份快照为准，不再使用签发时写进 JWT 的副本。Redis 不可读时按
 * {@code lumina.security.revocation.fail-mode} 处理，默认拒绝（503）。
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
@Component
public class JwtAuthenticationGatewayFilterFactory extends AbstractGatewayFilterFactory<JwtAuthenticationGatewayFilterFactory.Config> {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final String[] TRUSTED_IDENTITY_HEADERS = {
            "X-User-Id", "X-Username", "X-Tenant-Id", "X-Roles", "X-Permissions", "X-Agent-Id",
            // 网关内部令牌：由 GatewayTokenGlobalFilter 在认证之后下发，客户端不得自带
            Constants.GATEWAY_TOKEN_HEADER
    };

    private final JwtUtil jwtUtil;

    private final WhitelistConfig whitelistConfig;

    private final StringRedisTemplate stringRedisTemplate;

    /**
     * Redis 不可读时的行为：{@code closed}（默认）拒绝并返回 503；{@code open} 退回只信 JWT claims。
     * 网关模块不依赖 framework，所以与 RevocationProperties 各读一份同名配置
     */
    @Value("${lumina.security.revocation.fail-mode:closed}")
    private String failMode = "closed";

    public JwtAuthenticationGatewayFilterFactory(JwtUtil jwtUtil,
                                                 WhitelistConfig whitelistConfig,
                                                 StringRedisTemplate stringRedisTemplate) {
        super(Config.class);
        this.jwtUtil = jwtUtil;
        this.whitelistConfig = whitelistConfig;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {
            // 无论是否白名单，先剥离客户端可能携带的身份头，防止伪造身份透传到下游
            ServerHttpRequest strippedRequest = exchange.getRequest().mutate()
                    .headers(h -> {
                        for (String name : TRUSTED_IDENTITY_HEADERS) {
                            h.remove(name);
                        }
                    })
                    .build();
            exchange = exchange.mutate().request(strippedRequest).build();

            String path = exchange.getRequest().getURI().getPath();

            // 检查白名单（支持配置文件配置）
            if (whitelistConfig.isWhitelisted(path)) {
                log.debug("路径在白名单中，跳过认证: path={}", path);
                return chain.filter(exchange);
            }

            // 获取 Authorization header
            String authHeader = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);

            if (authHeader == null || !authHeader.startsWith("Bearer ")) {
                log.warn("缺少或无效的 Authorization header: path={}", path);
                return writeError(exchange, ErrorCode.TOKEN_MISSING, ErrorCode.TOKEN_MISSING.getMessage());
            }

            // 提取 token
            String token = authHeader.substring(7);

            LoginUser user;
            try {
                // 验证 token
                if (!jwtUtil.validateToken(token)) {
                    log.warn("Token 验证失败: path={}", path);
                    return writeError(exchange, ErrorCode.TOKEN_INVALID, ErrorCode.TOKEN_INVALID.getMessage());
                }

                // 解析 token 获取用户信息
                user = jwtUtil.parseTokenToLoginUser(token);
            } catch (Exception e) {
                log.error("Token 处理失败: path={}", path, e);
                return writeError(exchange, ErrorCode.TOKEN_INVALID, ErrorCode.TOKEN_INVALID.getMessage());
            }
            if (user == null || user.getUserId() == null) {
                log.warn("Token 缺少用户标识: path={}", path);
                return writeError(exchange, ErrorCode.SESSION_REVOKED, ErrorCode.SESSION_REVOKED.getMessage());
            }

            // 撤销状态（黑名单、身份快照、租户状态）存放在 Redis。Redis 访问是阻塞 I/O，只能以 Mono
            // 组合进链路并在 boundedElastic 上执行；网关的事件循环线程禁止 block()，以前每个请求都抛
            // "blocking not supported"，结果是黑名单检查永远"降级放行"、快照永远读不到
            ServerWebExchange strippedExchange = exchange;
            LoginUser loginUser = user;
            long issuedAt = loginUser.getLoginTime() != null ? loginUser.getLoginTime() / 1000 : 0L;
            return readEvidence(loginUser)
                    .flatMap(evidence -> {
                        IdentityDecision decision = IdentityRevocationPolicy.evaluate(issuedAt,
                                loginUser.getTenantId(), evidence, failClosed(), Instant.now().getEpochSecond());
                        if (!decision.isAllowed()) {
                            log.warn("请求被拒绝: status={}, reason={}, userId={}, path={}",
                                    decision.getStatus(), decision.getReason(), loginUser.getUserId(), path);
                            return reject(strippedExchange, decision);
                        }
                        return chain.filter(strippedExchange.mutate()
                                .request(authenticatedRequest(strippedExchange, loginUser, decision)).build());
                    });
        };
    }

    public static class Config {
        // 配置属性（如果需要）
    }

    /**
     * 是否 fail-closed：只有显式配置为 open 才降级放行，拼写错误一律按 closed 处理
     */
    boolean failClosed() {
        return !"open".equalsIgnoreCase(failMode == null ? "" : failMode.trim());
    }

    /**
     * 将认证通过的身份写入请求头，传递给下游服务（身份头已在入口统一剥离）
     */
    private static ServerHttpRequest authenticatedRequest(ServerWebExchange exchange, LoginUser loginUser,
                                                          IdentityDecision decision) {
        // 降级放行（fail-open）时没有快照，只能使用 JWT 自带的 claims
        String username = loginUser.getUsername();
        Long tenantId = loginUser.getTenantId() != null ? loginUser.getTenantId() : IdentityRevocationPolicy.PLATFORM_TENANT_ID;
        String roles = loginUser.getRoles() != null ? String.join(",", loginUser.getRoles()) : "";
        String permissions = loginUser.getPermissions() != null ? String.join(",", loginUser.getPermissions()) : "";
        if (decision.getIdentity() != null) {
            username = decision.getIdentity().getUsername();
            roles = String.join(",", decision.getIdentity().getRoles());
            permissions = String.join(",", decision.getIdentity().getPermissions());
        }
        log.debug("JWT 认证成功: username={}, degraded={}, path={}", username, decision.isDegraded(),
                exchange.getRequest().getURI().getPath());
        return exchange.getRequest().mutate()
                .header("X-User-Id", String.valueOf(loginUser.getUserId()))
                .header("X-Username", username != null ? username : "")
                .header("X-Tenant-Id", String.valueOf(tenantId))
                .header("X-Roles", roles)
                .header("X-Permissions", permissions)
                .build();
    }

    /**
     * 一次往返读齐黑名单、身份快照、租户状态；读不到按"存储不可用"处理
     */
    private Mono<IdentityRevocationPolicy.Evidence> readEvidence(LoginUser loginUser) {
        Long tenantId = loginUser.getTenantId() != null
                ? loginUser.getTenantId() : IdentityRevocationPolicy.PLATFORM_TENANT_ID;
        List<String> keys = List.of(
                IdentityCacheKeys.tokenBlacklist(loginUser.getToken()),
                IdentityCacheKeys.userIdentity(loginUser.getUserId()),
                IdentityCacheKeys.tenantState(tenantId));
        return Mono.fromCallable(() -> {
                    List<String> values = stringRedisTemplate.opsForValue().multiGet(keys);
                    if (values == null) {
                        return IdentityRevocationPolicy.Evidence.unavailable();
                    }
                    // 黑名单只看键是否存在；平台租户没有租户状态，对应位置恒为 null
                    return new IdentityRevocationPolicy.Evidence(true, values.get(0) != null, values.get(1), values.get(2));
                })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(e -> {
                    log.error("读取会话撤销状态失败: userId={}, error={}", loginUser.getUserId(), e.getMessage());
                    return Mono.just(IdentityRevocationPolicy.Evidence.unavailable());
                });
    }

    private Mono<Void> reject(ServerWebExchange exchange, IdentityDecision decision) {
        ErrorCode errorCode = decision.getErrorCode() != null ? decision.getErrorCode() : ErrorCode.UNAUTHORIZED;
        return writeError(exchange, errorCode, errorCode.getMessage());
    }

    /**
     * 写出统一错误体：HTTP 状态码与 R.code 一致，R.errCode 供前端区分会话失效、账号停用、租户停用等原因
     */
    private static Mono<Void> writeError(ServerWebExchange exchange, ErrorCode errorCode, String message) {
        exchange.getResponse().setStatusCode(HttpStatus.valueOf(errorCode.getHttpStatus()));
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        R<Void> body = new R<>(errorCode.getHttpStatus(), message, null);
        body.setErrCode(errorCode.getCode());
        DataBuffer buffer;
        try {
            buffer = exchange.getResponse().bufferFactory().wrap(OBJECT_MAPPER.writeValueAsBytes(body));
        } catch (Exception e) {
            log.error("写入认证错误响应失败", e);
            buffer = exchange.getResponse().bufferFactory()
                    .wrap(("{\"code\":" + errorCode.getHttpStatus() + ",\"msg\":\"" + message + "\"}")
                            .getBytes(StandardCharsets.UTF_8));
        }
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }
}
