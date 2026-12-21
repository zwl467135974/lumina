package io.lumina.framework.config;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * MyBatis-Plus 拦截器顺序测试
 *
 * <p>租户过滤必须排在分页之前：分页插件会改写 count 语句，租户条件要先进 SQL，
 * 否则会出现 Parameter index out of range，或者 count 不带租户条件而把别的租户的行数算进来。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class MyBatisPlusInterceptorOrderTest {

    @SuppressWarnings("unchecked")
    private static List<InnerInterceptor> innerInterceptors(MybatisPlusInterceptor interceptor) {
        return (List<InnerInterceptor>) ReflectionTestUtils.getField(interceptor, "interceptors");
    }

    @Test
    void withoutTenantHandlerOnlyPaginationAndOptimisticLockAreRegistered() {
        List<InnerInterceptor> inner = innerInterceptors(new MyBatisPlusConfig().mybatisPlusInterceptor(null));

        assertThat(inner).hasSize(2);
        assertThat(inner).noneMatch(TenantLineInnerInterceptor.class::isInstance);
        assertThat(inner.get(0)).isInstanceOf(PaginationInnerInterceptor.class);
        assertThat(inner.get(1)).isInstanceOf(OptimisticLockerInnerInterceptor.class);
    }

    @Test
    void tenantFilterIsRegisteredFirst() {
        TenantLineHandler handler = mock(TenantLineHandler.class);

        List<InnerInterceptor> inner = innerInterceptors(new MyBatisPlusConfig().mybatisPlusInterceptor(handler));

        assertThat(inner).hasSize(3);
        TenantLineInnerInterceptor tenant = (TenantLineInnerInterceptor) inner.get(0);
        assertThat(tenant.getTenantLineHandler()).isSameAs(handler);
        assertThat(inner.get(1)).isInstanceOf(PaginationInnerInterceptor.class);
        assertThat(inner.get(2)).isInstanceOf(OptimisticLockerInnerInterceptor.class);
    }
}
