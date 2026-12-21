package io.lumina.framework.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PermissionCheckProperties 单元测试
 *
 * <p>scope 只有两个合法值；写错时启动即失败，而不是悄悄落回某个范围。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class PermissionCheckPropertiesTest {

    @Test
    void defaultsToAll() throws Exception {
        PermissionCheckProperties properties = new PermissionCheckProperties();

        properties.afterPropertiesSet();

        assertThat(properties.getScope()).isEqualTo(PermissionCheckProperties.SCOPE_ALL);
        assertThat(properties.isBaseOnly()).isFalse();
    }

    @Test
    void baseOnlyScopeIsRecognisedCaseInsensitively() throws Exception {
        PermissionCheckProperties properties = new PermissionCheckProperties();
        properties.setScope("Base-Only");

        properties.afterPropertiesSet();

        assertThat(properties.isBaseOnly()).isTrue();
    }

    @Test
    void unknownScopeFailsFast() {
        PermissionCheckProperties properties = new PermissionCheckProperties();
        properties.setScope("off");

        assertThatThrownBy(properties::afterPropertiesSet)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("base-only");
    }
}
