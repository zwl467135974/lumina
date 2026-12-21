package io.lumina.framework.mybatis;

import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 租户 SQL 过滤自动配置的装配条件
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class TenantLineAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TenantLineAutoConfiguration.class));

    @Test
    void withoutDataSourceNothingIsRegistered() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(TenantLineHandler.class);
        });
    }

    @Test
    void dataSourceActivatesTheTenantFilter() {
        runner.withBean(DataSource.class, () -> mock(DataSource.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).getBean(TenantLineHandler.class).isInstanceOf(TenantLineHandlerImpl.class);
                });
    }

    @Test
    void aHandlerProvidedByTheApplicationIsNeverReplaced() {
        TenantLineHandler custom = mock(TenantLineHandler.class);

        runner.withBean(DataSource.class, () -> mock(DataSource.class))
                .withBean("customTenantLineHandler", TenantLineHandler.class, () -> custom)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).getBean(TenantLineHandler.class).isSameAs(custom);
                });
    }
}
