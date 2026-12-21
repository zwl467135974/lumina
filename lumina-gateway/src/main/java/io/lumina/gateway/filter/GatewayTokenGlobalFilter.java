package io.lumina.gateway.filter;

import io.lumina.common.constant.Constants;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 网关内部令牌全局过滤器
 *
 * <p>业务服务靠网关注入的身份头（X-User-Id 等）识别调用方，而能直连服务端口的人同样可以伪造
 * 这些头。网关在转发时附带 {@code lumina.security.gateway.token}，
 * 业务服务（{@code GatewayTrustInterceptor}）只接受带正确令牌的请求。
 * 默认 {@code required=true}：网关自己没配令牌就不启动——否则它转发的每个请求都会被
 * 业务服务以 401 拒绝，而且启动日志里看不出原因。
 *
 * <p>顺序：order=11，排在 JWT 过滤器（order=1，负责剥离客户端自带的令牌头）与
 * API Token 过滤器（order=10）之后，确保下发的是网关自己的令牌而不是客户端带来的。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Component
public class GatewayTokenGlobalFilter implements GlobalFilter, Ordered {

    /** 与下游服务共享的内部令牌 */
    @Value("${lumina.security.gateway.token:}")
    private String gatewayToken;

    /** 没配令牌时是否拒绝启动（默认 true） */
    @Value("${lumina.security.gateway.required:true}")
    private boolean required = true;

    @PostConstruct
    void validate() {
        if (StringUtils.hasText(gatewayToken)) {
            return;
        }
        if (required) {
            throw new IllegalStateException("网关内部令牌未配置：请设置 lumina.security.gateway.token"
                    + "（环境变量 LUMINA_GATEWAY_TOKEN，与各业务服务一致，生成方式：openssl rand -hex 32）。");
        }
        log.warn("网关内部令牌未配置（lumina.security.gateway.required=false）：不下发 X-Lumina-Gateway-Token，"
                + "业务服务必须在同样关闭校验的前提下运行，且服务端口只对网关可达。");
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!StringUtils.hasText(gatewayToken)) {
            return chain.filter(exchange);
        }
        ServerHttpRequest request = exchange.getRequest().mutate()
                .header(Constants.GATEWAY_TOKEN_HEADER, gatewayToken)
                .build();
        return chain.filter(exchange.mutate().request(request).build());
    }

    @Override
    public int getOrder() {
        return 11;
    }
}
