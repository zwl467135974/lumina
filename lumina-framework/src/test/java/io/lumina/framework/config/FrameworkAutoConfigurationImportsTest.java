package io.lumina.framework.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.ClassUtils;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import io.lumina.framework.web.GatewayTrustInterceptor;
import io.lumina.framework.web.IdentityWebAutoConfiguration;
import io.lumina.framework.web.PermissionCheckInterceptor;
import io.lumina.framework.web.TenantIsolationInterceptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * framework 自动配置清单测试
 *
 * <p>身份 / 权限 / 租户过滤这三样以前只在 base 模块，靠 base 的 {@code @Configuration} 注册；
 * 现在下沉到 framework 并走自动配置，任何引入 framework 的服务都自动获得。
 * 这里守住两点：清单里确实登记了；登记的类确实能被容器实例化。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class FrameworkAutoConfigurationImportsTest {

    private static final String IMPORTS =
            "META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports";

    @Test
    void identityAndTenantAutoConfigurationsAreListed() throws IOException {
        List<String> entries = new ClassPathResource(IMPORTS).getContentAsString(StandardCharsets.UTF_8)
                .lines()
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .toList();

        assertThat(entries).contains(
                "io.lumina.framework.web.IdentityWebAutoConfiguration",
                "io.lumina.framework.mybatis.TenantLineAutoConfiguration");
        for (String entry : entries) {
            assertThat(ClassUtils.isPresent(entry, null)).as("清单里的 %s 必须存在", entry).isTrue();
        }
    }

    @Test
    void identityAutoConfigurationIsInstantiableWithItsRequiredBeans() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(IdentityWebAutoConfiguration.class))
                .withBean(GatewayTrustInterceptor.class, () -> mock(GatewayTrustInterceptor.class))
                .withBean(TenantIsolationInterceptor.class, () -> mock(TenantIsolationInterceptor.class))
                .withBean(PermissionCheckInterceptor.class, () -> mock(PermissionCheckInterceptor.class))
                .withBean(PermissionCheckProperties.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(IdentityWebAutoConfiguration.class);
                    assertThat(context.getBean(IdentityWebAutoConfiguration.class))
                            .isInstanceOf(WebMvcConfigurer.class);
                });
    }
}
