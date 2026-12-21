package io.lumina.framework.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 网关信任配置单元测试
 *
 * <p>安全默认：没有令牌就不启动；显式关闭才放行；弱令牌与不完整的轮转配置同样启动失败。
 * 既直接调用校验，也走一遍真实的 Spring 属性绑定，确认 {@code previous-tokens} 这类
 * 带连字符的键能绑上、校验确实在容器里执行。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class GatewayTrustPropertiesTest {

    private static final String STRONG = "0123456789abcdef0123456789abcdef0123456789abcdef";

    private static final String OLD = "ffffffffffffffffffffffffffffffffffffffffffffffff";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(BindingConfig.class);

    @Configuration
    @EnableConfigurationProperties(GatewayTrustProperties.class)
    static class BindingConfig {
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    @Test
    void requiredIsTheDefaultSoAMissingTokenStopsStartup() {
        GatewayTrustProperties properties = new GatewayTrustProperties();

        assertThat(properties.isRequired()).isTrue();
        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("LUMINA_GATEWAY_TOKEN")
                .hasMessageContaining("required=false");
    }

    @Test
    void blankTokensCountAsMissing() {
        GatewayTrustProperties properties = new GatewayTrustProperties();
        properties.setToken("   ");
        properties.setPreviousTokens(List.of("", "  "));

        assertThat(properties.acceptedTokens()).isEmpty();
        assertThatThrownBy(properties::validate).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aStrongTokenPassesAndIsAccepted() {
        GatewayTrustProperties properties = new GatewayTrustProperties();
        properties.setToken("  " + STRONG + "  ");

        properties.validate();

        assertThat(properties.acceptedTokens()).containsExactly(STRONG);
    }

    @Test
    void weakTokensStopStartup() {
        GatewayTrustProperties shortCurrent = new GatewayTrustProperties();
        shortCurrent.setToken("s3cret");
        assertThatThrownBy(shortCurrent::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("至少 32");

        GatewayTrustProperties shortPrevious = new GatewayTrustProperties();
        shortPrevious.setToken(STRONG);
        shortPrevious.setPreviousTokens(List.of("old-but-short"));
        assertThatThrownBy(shortPrevious::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("至少 32");
    }

    @Test
    void previousTokensAreOnlyAllowedAlongsideACurrentToken() {
        GatewayTrustProperties properties = new GatewayTrustProperties();
        properties.setPreviousTokens(List.of(OLD));

        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("token 不能为空");
    }

    @Test
    void rotationAcceptsCurrentAndPreviousTokensWithoutDuplicates() {
        GatewayTrustProperties properties = new GatewayTrustProperties();
        properties.setToken(STRONG);
        properties.setPreviousTokens(List.of(OLD, "", STRONG, OLD));

        properties.validate();

        assertThat(properties.acceptedTokens()).containsExactly(STRONG, OLD);
    }

    @Test
    void explicitlyNotRequiredLetsTheServiceStartWithoutAToken() {
        GatewayTrustProperties properties = new GatewayTrustProperties();
        properties.setRequired(false);

        properties.validate();

        assertThat(properties.acceptedTokens()).isEmpty();
    }

    @Test
    void springBindingRunsTheValidation() {
        runner.run(context -> {
            assertThat(context).hasFailed();
            assertThat(rootCause(context.getStartupFailure())).isInstanceOf(IllegalStateException.class);
        });

        runner.withPropertyValues("lumina.security.gateway.required=false")
                .run(context -> assertThat(context).hasNotFailed());

        runner.withPropertyValues("lumina.security.gateway.token=" + STRONG,
                        "lumina.security.gateway.previous-tokens=" + OLD + "," + OLD)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    GatewayTrustProperties properties = context.getBean(GatewayTrustProperties.class);
                    assertThat(properties.acceptedTokens()).containsExactly(STRONG, OLD);
                });

        runner.withPropertyValues("lumina.security.gateway.token=too-short")
                .run(context -> assertThat(context).hasFailed());
    }
}
