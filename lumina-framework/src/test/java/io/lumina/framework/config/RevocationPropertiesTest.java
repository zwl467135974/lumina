package io.lumina.framework.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RevocationProperties 单元测试
 *
 * <p>安全默认：没有配置时 fail-closed；只有显式写 open 才降级（大小写不敏感）。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class RevocationPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(RevocationPropertiesTest.BindingConfig.class);

    @EnableConfigurationProperties(RevocationProperties.class)
    static class BindingConfig {
    }

    @Test
    void failClosedIsTheDefault() {
        RevocationProperties properties = new RevocationProperties();

        assertThat(properties.getFailMode()).isEqualTo(RevocationProperties.FailMode.CLOSED);
        assertThat(properties.isFailClosed()).isTrue();
    }

    @Test
    void bindingReadsBothModes() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(RevocationProperties.class).isFailClosed()).isTrue();
        });

        runner.withPropertyValues("lumina.security.revocation.fail-mode=open")
                .run(context -> assertThat(context.getBean(RevocationProperties.class).isFailClosed()).isFalse());

        runner.withPropertyValues("lumina.security.revocation.fail-mode=CLOSED")
                .run(context -> assertThat(context.getBean(RevocationProperties.class).isFailClosed()).isTrue());
    }

    @Test
    void anUnknownModeFailsStartupInsteadOfSilentlyFailingOpen() {
        runner.withPropertyValues("lumina.security.revocation.fail-mode=maybe")
                .run(context -> assertThat(context).hasFailed());
    }
}
