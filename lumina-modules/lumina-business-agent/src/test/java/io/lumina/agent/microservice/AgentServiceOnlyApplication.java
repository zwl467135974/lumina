package io.lumina.agent.microservice;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 微服务模式下 Agent 服务的等价启动类（仅测试使用）
 *
 * <p>{@code LuminaAgentApplication} 扫描 io.lumina，而 agent 模块的测试依赖里有 base，
 * 所以普通集成测试启动出来的是"单体式"上下文——身份拦截器、租户过滤在 v3.15 之前只在 base，
 * 这些测试照样能过，掩盖了"Agent 服务自己的 jar 里根本没有这些类"的问题。
 *
 * <p>这里复刻 {@code LuminaAgentApplication} 的扫描范围（等价于 @SpringBootApplication 的三个注解，
 * 只是为了加排除过滤器才拆开写），把 base 与 standalone 的 Bean 排除掉，得到的 Bean 集合
 * 与真实部署的 Agent 服务一致（其运行时依赖是 common / framework / agent-core / notification，没有 base）。
 *
 * <p>{@code LuminaAgentApplication} 本身也必须排除：它带有自己的 @ComponentScan("io.lumina") 且没有排除规则，
 * 一旦被本类扫进来就会作为嵌套配置类再扫一遍，把 base 整个带回来。
 *
 * <p>放在子包而不是 io.lumina.agent：同包出现两个 {@code @SpringBootConfiguration} 会让所有
 * 未显式指定配置类的 @SpringBootTest 报错。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@EnableDiscoveryClient
@EnableScheduling
// 第二个排除过滤器是 @SpringBootApplication 自带的那一个：自动配置类不按普通配置类扫描。
// 少了它，本类被 LuminaAgentApplication 当成嵌套配置类扫进来时，框架的自动配置类（如租户过滤的
// TenantLineAutoConfiguration）会被提前注册成普通配置，@ConditionalOnBean(DataSource) 在数据源定义之前求值、
// 被跳过——所有基于 LuminaAgentApplication 的集成测试就一直跑在"没有租户 SQL 过滤"的状态下
@ComponentScan(basePackages = "io.lumina",
        excludeFilters = {
                @ComponentScan.Filter(
                        type = FilterType.REGEX,
                        pattern = {"io\\.lumina\\.base\\..*", "io\\.lumina\\.standalone\\..*",
                                "io\\.lumina\\.agent\\.LuminaAgentApplication"}),
                @ComponentScan.Filter(
                        type = FilterType.CUSTOM,
                        classes = org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter.class)})
@MapperScan({"io.lumina.agent.infrastructure.mapper", "io.lumina.framework.infrastructure.mapper"})
class AgentServiceOnlyApplication {
}
