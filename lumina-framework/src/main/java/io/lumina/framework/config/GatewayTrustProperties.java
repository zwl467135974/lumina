package io.lumina.framework.config;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * 网关信任配置（lumina.security.gateway.*）
 *
 * <p>微服务模式下，业务服务靠网关注入的身份头（X-User-Id 等）识别调用方。能直连服务端口的人
 * 同样可以伪造这些头——包括 {@code X-Roles: SUPER_ADMIN}。所以经网关部署的服务必须配置内部令牌：
 * 网关在转发时附带它，{@link io.lumina.framework.web.GatewayTrustInterceptor} 校验它，
 * 不带令牌的直连请求一律 401。
 *
 * <p>默认 {@code required=true}：没有配置令牌（或全是空白）时启动失败。这是安全默认——
 * 靠"记得在模板里配上"迟早会漏。单体模式自己做 JWT 认证、入口过滤器会剥离客户端携带的身份头，
 * 没有这条信任通道，在它的 application.yml 里显式设为 {@code required=false}。
 * 本地不经网关直连调试某个服务时，同样显式设为 false，或临时给一个令牌。
 *
 * <p>令牌轮转：先把新令牌写进所有服务的 {@code token}、旧令牌写进 {@code previous-tokens}
 * （此时两个都接受），再切换网关下发的令牌，最后从 {@code previous-tokens} 移除旧令牌。
 * 任一步都有旧令牌兜底，滚动升级期间不会出现 401 窗口。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Data
@Component
@ConfigurationProperties(prefix = "lumina.security.gateway")
public class GatewayTrustProperties {

    /** 令牌的最小长度：低于它就是可被穷举的弱令牌 */
    static final int MIN_TOKEN_LENGTH = 32;

    /** 网关当前下发的内部令牌 */
    private String token = "";

    /** 轮转期仍然接受的旧令牌 */
    private List<String> previousTokens = new ArrayList<>();

    /**
     * 是否必须配置令牌，默认 true。设为 false 表示明确接受"服务端口只对网关可达"这一前提，
     * 启动时会打一条告警
     */
    private boolean required = true;

    /** 当前令牌与仍被接受的旧令牌（去掉空白项） */
    public List<String> acceptedTokens() {
        List<String> accepted = new ArrayList<>();
        if (StringUtils.hasText(token)) {
            accepted.add(token.trim());
        }
        if (previousTokens != null) {
            for (String previous : previousTokens) {
                if (StringUtils.hasText(previous) && !accepted.contains(previous.trim())) {
                    accepted.add(previous.trim());
                }
            }
        }
        return accepted;
    }

    @PostConstruct
    void validate() {
        List<String> accepted = acceptedTokens();
        if (accepted.isEmpty()) {
            if (required) {
                throw new IllegalStateException("网关信任令牌未配置：服务会无条件信任 X-User-Id、X-Roles 等身份头，"
                        + "能直连服务端口的人可以冒充任何用户。请设置 lumina.security.gateway.token"
                        + "（环境变量 LUMINA_GATEWAY_TOKEN，生成方式：openssl rand -hex 32）。"
                        + "单体模式或不经网关的本地调试请显式设置 lumina.security.gateway.required=false。");
            }
            log.warn("网关信任令牌未配置（lumina.security.gateway.required=false）："
                    + "服务无条件信任身份头，必须保证服务端口只对网关可达。");
            return;
        }
        if (!StringUtils.hasText(token)) {
            throw new IllegalStateException("lumina.security.gateway.token 不能为空："
                    + "previous-tokens 只用于轮转期接受旧令牌，当前令牌必须配置。");
        }
        for (String candidate : accepted) {
            if (candidate.length() < MIN_TOKEN_LENGTH) {
                throw new IllegalStateException("网关信任令牌强度不足：至少 " + MIN_TOKEN_LENGTH
                        + " 个字符（生成方式：openssl rand -hex 32）。");
            }
        }
    }
}
