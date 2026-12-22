package io.lumina.agent.api.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;

/**
 * 解析请求的来源 IP
 *
 * <p>网关 / 反向代理之后的真实 IP 在 {@code X-Forwarded-For}（取第一段）或 {@code X-Real-IP}；
 * 微服务模式下这些头由网关写入（客户端自带的转发头由网关负责清理）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
final class ClientIpSupport {

    private ClientIpSupport() {
    }

    static String resolve(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (StringUtils.hasText(forwarded)) {
            String first = forwarded.split(",")[0].trim();
            if (StringUtils.hasText(first)) {
                return first;
            }
        }
        String realIp = request.getHeader("X-Real-IP");
        if (StringUtils.hasText(realIp)) {
            return realIp.trim();
        }
        return request.getRemoteAddr();
    }
}
