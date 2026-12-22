package io.lumina.agent.channel;

import io.lumina.agent.infrastructure.entity.ChannelConversationDO;
import io.lumina.agent.infrastructure.entity.ChannelIdentityDO;
import io.lumina.agent.infrastructure.entity.InboundChannelDO;
import org.apache.ibatis.reflection.Reflector;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 通道实体与 MyBatis 反射的兼容性
 *
 * <p>实体上用 Lombok 生成 getter 时，再手写一个 {@code isXxx()} 形式的便捷方法会与字段 getter 在同一个
 * 属性上形成重载 getter，MyBatis 构建 Reflector 时直接抛 "Illegal overloaded getter method with ambiguous
 * type"——现象是插入 / 查询全部失败（冒烟里踩过：{@code isEnabled()} 撞上 {@code getEnabled()}）。
 * 这里在单测里把三个实体都过一遍 Reflector，回归会立刻暴露。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ChannelEntityMappingTest {

    @Test
    void entitiesHaveNoAmbiguousOrOverloadedGetters() {
        for (Class<?> entity : new Class<?>[]{InboundChannelDO.class, ChannelIdentityDO.class, ChannelConversationDO.class}) {
            Reflector reflector = new Reflector(entity);
            assertThat(reflector.getGetablePropertyNames()).as(entity.getSimpleName()).isNotEmpty();
        }
    }

    @Test
    void enabledFlagHelperDoesNotCollideWithTheLombokGetter() {
        InboundChannelDO channel = new InboundChannelDO();
        channel.setEnabled(1);
        assertThat(channel.enabledNow()).isTrue();
        assertThat(channel.getEnabled()).isEqualTo(1);
        channel.setEnabled(0);
        assertThat(channel.enabledNow()).isFalse();
        channel.setEnabled(null);
        assertThat(channel.enabledNow()).isFalse();
        assertThat(channel.allowsUnbound()).isFalse();
        channel.setAllowUnbound(1);
        assertThat(channel.allowsUnbound()).isTrue();
    }
}
