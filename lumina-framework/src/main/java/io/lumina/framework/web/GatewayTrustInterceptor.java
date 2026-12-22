package io.lumina.framework.web;

import io.lumina.common.constant.Constants;
import io.lumina.framework.config.GatewayTrustProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * 网关信任拦截器
 *
 * <p>身份头（X-User-Id 等）是网关认证之后注入的，服务端无条件信任。能直连服务端口的人
 * 也能伪造这些头——包括 X-Roles: SUPER_ADMIN。所以配置了内部令牌的服务，只接受
 * 带正确 {@value #GATEWAY_TOKEN_HEADER} 的请求；网关负责剥离客户端自带的该头并附上真实令牌。
 *
 * <p>排在身份拦截器之前（order=0）：不可信的请求连 BaseContext 都不应该初始化。
 * 令牌默认必须配置（{@code lumina.security.gateway.required=true}，未配置时启动失败）；
 * 显式关闭后才会在未配置时放行，由网络层保证服务只经网关可达。轮转期同时接受当前令牌与旧令牌。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GatewayTrustInterceptor implements HandlerInterceptor {

    /** 网关转发请求时附带的内部令牌头 */
    public static final String GATEWAY_TOKEN_HEADER = Constants.GATEWAY_TOKEN_HEADER;

    private static final String REJECTED_BODY =
            "{\"code\":401,\"errCode\":401,\"msg\":\"请求未经网关转发\"}";

    private final GatewayTrustProperties properties;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (isTrusted(request)) {
            return true;
        }

        log.warn("拒绝未经网关转发的请求: path={}, remote={}", request.getRequestURI(), request.getRemoteAddr());
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getOutputStream().write(REJECTED_BODY.getBytes(StandardCharsets.UTF_8));
        return false;
    }

    /**
     * 请求是否经网关转发：附带受信任的内部令牌。未配置令牌（显式关闭）时恒为 true。
     *
     * <p>独立于拦截器机制暴露，供不走 Spring MVC 拦截器链的入口（如原生 Servlet 端点）复用同一信任判定。
     */
    public boolean isTrusted(HttpServletRequest request) {
        List<String> accepted = properties.acceptedTokens();
        if (accepted.isEmpty()) {
            // 显式关闭（required=false 且未配置令牌）：启动时已告警
            return true;
        }
        String presented = request.getHeader(GATEWAY_TOKEN_HEADER);
        return presented != null && matchesAny(accepted, presented);
    }

    /** 常数时间比较：逐个比较当前令牌与仍被接受的旧令牌，不因前缀相同而提前返回 */
    private static boolean matchesAny(List<String> accepted, String presented) {
        byte[] presentedBytes = presented.getBytes(StandardCharsets.UTF_8);
        boolean matched = false;
        for (String candidate : accepted) {
            matched |= MessageDigest.isEqual(candidate.getBytes(StandardCharsets.UTF_8), presentedBytes);
        }
        return matched;
    }
}
