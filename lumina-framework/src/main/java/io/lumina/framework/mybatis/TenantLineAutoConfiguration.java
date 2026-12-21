package io.lumina.framework.mybatis;

import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Bean;

import javax.sql.DataSource;

/**
 * 租户 SQL 过滤自动配置
 *
 * <p>有数据源时注册 {@link TenantLineHandlerImpl}；{@code MyBatisPlusConfig} 发现这个 Bean 后，
 * 会把多租户拦截器排在分页拦截器之前。没有数据源的服务（例如不落库的工具进程）不受影响。
 *
 * <p>必须排在 Druid / Spring 的数据源自动配置之后，否则 {@code @ConditionalOnBean(DataSource.class)}
 * 求值时数据源 Bean 定义还没注册。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class,
        afterName = "com.alibaba.druid.spring.boot3.autoconfigure.DruidDataSourceAutoConfigure")
@ConditionalOnClass(TenantLineHandler.class)
@ConditionalOnBean(DataSource.class)
public class TenantLineAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(TenantLineHandler.class)
    public TenantLineHandlerImpl tenantLineHandler(DataSource dataSource) {
        return new TenantLineHandlerImpl(dataSource);
    }
}
