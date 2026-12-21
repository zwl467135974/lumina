package io.lumina.standalone.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lumina.base.api.vo.apitoken.ApiTokenUserVO;
import io.lumina.base.service.ApiTokenService;
import io.lumina.base.service.UserIdentityService;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.LoginUser;
import io.lumina.common.core.R;
import io.lumina.common.identity.IdentityDecision;
import io.lumina.common.identity.IdentityRevocationPolicy;
import io.lumina.common.util.JwtUtil;
import io.lumina.standalone.config.WhitelistConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 单体模式 JWT 认证过滤器
 *
 * <p>逻辑移植自 gateway 的 JwtAuthenticationGatewayFilterFactory（WebFlux，不能直接复用），
 * 在单体模式下替代 Gateway 完成认证：
 * <ol>
 *   <li>入口先剥离客户端携带的身份头（X-User-Id 等），防止伪造身份透传到下游拦截器</li>
 *   <li>白名单路径直接放行</li>
 *   <li>校验 Authorization: Bearer Token（签名 + 过期时间）</li>
 *   <li>校验会话仍然有效：登出黑名单、身份快照（账号启用、会话下限）、租户状态——
 *       与网关读取同一份 Redis 数据、共用同一段判定规则</li>
 *   <li>将权威身份（角色、权限取自身份快照）注回 X-User-Id 等请求头，
 *       交由 TenantIsolationInterceptor 初始化 BaseContext</li>
 * </ol>
 *
 * @author Lumina Team
 * @since 3.4.0
 */
@Slf4j
public class StandaloneJwtFilter extends OncePerRequestFilter {

    private static final String[] TRUSTED_IDENTITY_HEADERS = {
            "X-User-Id", "X-Username", "X-Tenant-Id", "X-Roles", "X-Permissions", "X-Agent-Id"
    };

    private final JwtUtil jwtUtil;

    private final WhitelistConfig whitelistConfig;

    private final UserIdentityService userIdentityService;

    private final ObjectMapper objectMapper;

    /** API Token 校验服务（可选依赖，未启用 ApiToken 时为 null） */
    private final ApiTokenService apiTokenService;

    public StandaloneJwtFilter(JwtUtil jwtUtil,
                               WhitelistConfig whitelistConfig,
                               UserIdentityService userIdentityService,
                               ObjectMapper objectMapper) {
        this(jwtUtil, whitelistConfig, userIdentityService, objectMapper, null);
    }

    public StandaloneJwtFilter(JwtUtil jwtUtil,
                               WhitelistConfig whitelistConfig,
                               UserIdentityService userIdentityService,
                               ObjectMapper objectMapper,
                               ApiTokenService apiTokenService) {
        this.jwtUtil = jwtUtil;
        this.whitelistConfig = whitelistConfig;
        this.userIdentityService = userIdentityService;
        this.objectMapper = objectMapper;
        this.apiTokenService = apiTokenService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        // 无论是否白名单，先剥离客户端可能携带的身份头，防止伪造身份（mirror gateway 的安全修复）
        IdentityHeaderRequestWrapper wrapped = new IdentityHeaderRequestWrapper(request);

        String path = request.getRequestURI();

        // 检查白名单（支持配置文件配置）
        if (whitelistConfig.isWhitelisted(path)) {
            log.debug("路径在白名单中，跳过认证: path={}", path);
            filterChain.doFilter(wrapped, response);
            return;
        }

        // 获取 Authorization header
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            log.warn("缺少或无效的 Authorization header: path={}", path);
            reject(response, ErrorCode.TOKEN_MISSING, ErrorCode.TOKEN_MISSING.getMessage());
            return;
        }

        // 提取 token
        String token = authHeader.substring(7);

        // API Token 分支：OpenAI 兼容端点（/v1/**）用 sk- 前缀的 API Token 认证
        // 委托给 ApiTokenService 校验（含账号停用、租户停用/到期的即时判断），校验通过后注入与 JWT 路径一致的身份头
        if (token.startsWith("sk-")) {
            if (apiTokenService == null) {
                log.warn("API Token 认证未启用（ApiTokenService 未配置）: path={}", path);
                reject(response, ErrorCode.TOKEN_INVALID, "API Token 认证未启用");
                return;
            }
            try {
                ApiTokenUserVO tokenUser = apiTokenService.validateToken(token);
                if (tokenUser == null) {
                    log.warn("API Token 校验失败、已过期或当前不可用: path={}", path);
                    reject(response, ErrorCode.TOKEN_INVALID, "无效、已过期或当前不可用的 API Token");
                    return;
                }
                if (tokenUser.getUserId() != null) {
                    wrapped.setIdentityHeader("X-User-Id", String.valueOf(tokenUser.getUserId()));
                }
                if (tokenUser.getAgentId() != null) {
                    // Agent 凭据作为独立身份：注入 X-Agent-Id，userId 保持为空
                    wrapped.setIdentityHeader("X-Agent-Id", String.valueOf(tokenUser.getAgentId()));
                }
                wrapped.setIdentityHeader("X-Username",
                        tokenUser.getUsername() != null ? tokenUser.getUsername() : "");
                wrapped.setIdentityHeader("X-Tenant-Id",
                        tokenUser.getTenantId() != null ? String.valueOf(tokenUser.getTenantId()) : "0");
                wrapped.setIdentityHeader("X-Roles",
                        tokenUser.getRoles() != null ? tokenUser.getRoles() : "");
                wrapped.setIdentityHeader("X-Permissions",
                        tokenUser.getScopes() != null ? tokenUser.getScopes() : "");
                log.debug("API Token 认证成功: userId={}, agentId={}, path={}",
                        tokenUser.getUserId(), tokenUser.getAgentId(), path);
                filterChain.doFilter(wrapped, response);
                return;
            } catch (Exception e) {
                log.error("API Token 处理失败: path={}", path, e);
                reject(response, ErrorCode.TOKEN_INVALID, "API Token 处理失败");
                return;
            }
        }

        try {
            // 验证 token（签名 + 有效期）
            if (!jwtUtil.validateToken(token)) {
                log.warn("Token 验证失败: path={}", path);
                reject(response, ErrorCode.TOKEN_INVALID, ErrorCode.TOKEN_INVALID.getMessage());
                return;
            }

            // 解析 token 获取用户信息
            LoginUser loginUser = jwtUtil.parseTokenToLoginUser(token);
            if (loginUser == null) {
                reject(response, ErrorCode.TOKEN_INVALID, ErrorCode.TOKEN_INVALID.getMessage());
                return;
            }
            loginUser.setToken(token);

            // 会话是否仍然有效：登出、账号停用、强制下线、改密码、租户停用/到期都在这里即时生效
            IdentityDecision decision = userIdentityService.authenticate(loginUser);
            if (!decision.isAllowed()) {
                log.warn("请求被拒绝: status={}, reason={}, userId={}, path={}",
                        decision.getStatus(), decision.getReason(), loginUser.getUserId(), path);
                reject(response, decision);
                return;
            }

            // 将权威身份注回请求头，交由 TenantIsolationInterceptor 初始化 BaseContext
            wrapped.setIdentityHeader("X-User-Id", String.valueOf(loginUser.getUserId()));
            wrapped.setIdentityHeader("X-Username", usernameOf(loginUser, decision));
            wrapped.setIdentityHeader("X-Tenant-Id", String.valueOf(tenantIdOf(loginUser)));
            wrapped.setIdentityHeader("X-Roles", String.join(",", rolesOf(loginUser, decision)));
            wrapped.setIdentityHeader("X-Permissions", String.join(",", permissionsOf(loginUser, decision)));

            log.debug("JWT 认证成功: username={}, path={}", loginUser.getUsername(), path);

        } catch (Exception e) {
            log.error("Token 处理失败: path={}", path, e);
            reject(response, ErrorCode.TOKEN_INVALID, "Token 处理失败");
            return;
        }

        filterChain.doFilter(wrapped, response);
    }

    /**
     * 降级放行（fail-open）时没有身份快照，只能使用 JWT 自带的 claims
     */
    private static String usernameOf(LoginUser loginUser, IdentityDecision decision) {
        if (decision.getIdentity() != null && decision.getIdentity().getUsername() != null) {
            return decision.getIdentity().getUsername();
        }
        return loginUser.getUsername() != null ? loginUser.getUsername() : "";
    }

    private static long tenantIdOf(LoginUser loginUser) {
        return loginUser.getTenantId() != null ? loginUser.getTenantId() : IdentityRevocationPolicy.PLATFORM_TENANT_ID;
    }

    private static String[] rolesOf(LoginUser loginUser, IdentityDecision decision) {
        if (decision.getIdentity() != null) {
            return decision.getIdentity().getRoles().toArray(new String[0]);
        }
        return loginUser.getRoles() != null ? loginUser.getRoles() : new String[0];
    }

    private static String[] permissionsOf(LoginUser loginUser, IdentityDecision decision) {
        if (decision.getIdentity() != null) {
            return decision.getIdentity().getPermissions().toArray(new String[0]);
        }
        return loginUser.getPermissions() != null ? loginUser.getPermissions() : new String[0];
    }

    /**
     * 写出统一错误体：HTTP 状态码取自错误码（会话失效 401、租户停用 403、存储不可用 503）
     */
    private void reject(HttpServletResponse response, IdentityDecision decision) throws IOException {
        ErrorCode errorCode = decision.getErrorCode() != null ? decision.getErrorCode() : ErrorCode.UNAUTHORIZED;
        reject(response, errorCode, errorCode.getMessage());
    }

    /**
     * 返回错误码对应的统一响应体
     */
    private void reject(HttpServletResponse response, ErrorCode errorCode, String message) throws IOException {
        response.setStatus(errorCode.getHttpStatus());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        R<Void> body = new R<>(errorCode.getHttpStatus(), message, null);
        body.setErrCode(errorCode.getCode());
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }

    /**
     * 身份头重写包装器：屏蔽客户端携带的身份头，仅暴露认证通过后注入的可信身份头
     */
    private static class IdentityHeaderRequestWrapper extends HttpServletRequestWrapper {

        /**
         * 认证通过后注入的可信身份头（key 为小写头名）
         */
        private final Map<String, String> identityHeaders = new LinkedHashMap<>();

        IdentityHeaderRequestWrapper(HttpServletRequest request) {
            super(request);
        }

        void setIdentityHeader(String name, String value) {
            identityHeaders.put(name.toLowerCase(), value);
        }

        private boolean isIdentityHeader(String name) {
            for (String trusted : TRUSTED_IDENTITY_HEADERS) {
                if (trusted.equalsIgnoreCase(name)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public String getHeader(String name) {
            if (isIdentityHeader(name)) {
                return identityHeaders.get(name.toLowerCase());
            }
            return super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            if (isIdentityHeader(name)) {
                String value = identityHeaders.get(name.toLowerCase());
                return value != null
                        ? Collections.enumeration(Collections.singletonList(value))
                        : Collections.emptyEnumeration();
            }
            return super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            Set<String> names = new LinkedHashSet<>();
            Enumeration<String> original = super.getHeaderNames();
            while (original != null && original.hasMoreElements()) {
                String name = original.nextElement();
                if (!isIdentityHeader(name)) {
                    names.add(name);
                }
            }
            names.addAll(identityHeaders.keySet());
            return Collections.enumeration(names);
        }
    }
}
