package io.lumina.agent.microservice;

import com.jayway.jsonpath.JsonPath;
import io.lumina.common.core.BaseContext;
import io.lumina.framework.config.MyBatisPlusConfig;
import io.lumina.framework.web.GatewayTrustInterceptor;
import io.lumina.framework.web.PermissionCheckInterceptor;
import io.lumina.framework.web.TenantIsolationInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 微服务模式下 Agent 服务的身份链与权限校验
 *
 * <p>背景：v3.15 之前，租户拦截器、权限拦截器、MyBatis 租户过滤全部只在 base 模块，而 Agent 服务的
 * 运行时依赖里没有 base。微服务模式下 Agent 服务既不读网关传来的身份，SQL 也不带租户条件，
 * 所有请求都以租户 0 的身份执行。普通集成测试带着 base 一起启动，所以从未暴露。
 *
 * <p>这里用 {@link AgentServiceOnlyApplication} 排除 base 的 Bean，在"只剩 Agent 服务自己"的上下文里
 * 用 HTTP 验证三件事：身份头被读取、SQL 按租户过滤、权限注解真的生效。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@SpringBootTest(classes = AgentServiceOnlyApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MicroserviceModeWiringTest {

    private static final long TENANT_A = 9421L;

    private static final long TENANT_B = 9422L;

    private static final long USER_A = 94201L;

    private static final long USER_B = 94202L;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbcTemplate;

    private long agentA;

    private long agentB;

    @BeforeEach
    void seedOneAgentPerTenant() {
        jdbcTemplate = new JdbcTemplate(dataSource);
        agentA = insertAgent("microservice-wiring-a", TENANT_A);
        agentB = insertAgent("microservice-wiring-b", TENANT_B);
    }

    @AfterEach
    void removeAgents() {
        jdbcTemplate.update("DELETE FROM lumina_agent WHERE agent_id IN (?, ?)", agentA, agentB);
        BaseContext.clear();
    }

    @Test
    void contextIsTheAgentServiceAloneAndCarriesTheIdentityChain() {
        List<String> controllerPackages = Arrays.stream(context.getBeanNamesForAnnotation(RestController.class))
                .map(name -> ClassUtils.getUserClass(context.getType(name)).getPackageName())
                .toList();
        assertThat(controllerPackages)
                .as("上下文里不能有 base 的 Controller，否则就不是微服务模式的 Bean 集合")
                .noneMatch(pkg -> pkg.startsWith("io.lumina.base"));
        assertThat(controllerPackages).anyMatch(pkg -> pkg.startsWith("io.lumina.agent"));

        // 身份链三件套 + 租户 SQL 过滤都来自 framework，随 Agent 服务的 jar 一起发布
        assertThat(context.getBeansOfType(GatewayTrustInterceptor.class)).hasSize(1);
        assertThat(context.getBeansOfType(TenantIsolationInterceptor.class)).hasSize(1);
        assertThat(context.getBeansOfType(PermissionCheckInterceptor.class)).hasSize(1);
        assertThat(context.getBeansOfType(MyBatisPlusConfig.class)).hasSize(1);
        assertThat(GatewayTrustInterceptor.class.getProtectionDomain().getCodeSource().getLocation().toString())
                .contains("lumina-framework");
    }

    @Test
    @SuppressWarnings("unchecked")
    void queriesAreFilteredByTheTokenTenants() throws Exception {
        // 租户 A：只看到自己的 Agent（按名称过滤到两个测试 Agent，避免别的用例遗留数据干扰）
        String asA = mockMvc.perform(as(get("/api/v1/agents?agentName=microservice-wiring&pageSize=50"), USER_A, TENANT_A, "agent:list"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        assertThat((List<Number>) JsonPath.read(asA, "$.data.list[*].agentId"))
                .extracting(Number::longValue)
                .containsExactly(agentA);

        // 租户 B：只看到自己的
        String asB = mockMvc.perform(as(get("/api/v1/agents?agentName=microservice-wiring&pageSize=50"), USER_B, TENANT_B, "agent:list"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        assertThat((List<Number>) JsonPath.read(asB, "$.data.list[*].agentId"))
                .extracting(Number::longValue)
                .containsExactly(agentB);

        // 租户 A 拿着租户 B 的 Agent ID 也读不到
        mockMvc.perform(as(get("/api/v1/agents/" + agentB), USER_A, TENANT_A, "agent:list"))
                .andExpect(jsonPath("$.code", not(200)))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void permissionAnnotationsAreEnforcedWithoutTheBaseModule() throws Exception {
        // 只有查看权限：能看列表，不能创建、不能进模型供应商管理
        mockMvc.perform(as(get("/api/v1/agents?agentName=microservice-wiring&pageSize=50"), USER_A, TENANT_A, "agent:list"))
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(as(post("/api/v1/agents"), USER_A, TENANT_A, "agent:list")
                        .contentType("application/json").content("{\"agentName\":\"x\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));
        mockMvc.perform(as(get("/api/v1/llm-providers"), USER_A, TENANT_A, "agent:list,agent:execute"))
                .andExpect(jsonPath("$.code").value(403));
        mockMvc.perform(as(get("/api/v1/mcp/servers"), USER_A, TENANT_A, "agent:list,agent:execute"))
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    void openProtocolPathsReadTheIdentityToo() throws Exception {
        // /v1/** 不在 /api/** 之内：身份拦截器必须单独覆盖，否则 API Token 用户一律按租户 0 执行
        String models = mockMvc.perform(as(get("/v1/models"), USER_B, TENANT_B, "agent:execute"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat((List<String>) JsonPath.read(models, "$.data[*].id")).contains("agent-" + agentB);
    }

    @Test
    void directAccessWithoutIdentityIsRejected() throws Exception {
        // 绕过网关直连服务端口：没有身份头，连身份头都可以随意编造的通道上不能给出任何数据
        mockMvc.perform(get("/api/v1/agents"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(401));
        mockMvc.perform(get("/v1/models"))
                .andExpect(status().isUnauthorized());
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, long userId, long tenantId,
                                            String permissions) {
        return request.header("X-User-Id", String.valueOf(userId))
                .header("X-Tenant-Id", String.valueOf(tenantId))
                .header("X-Permissions", permissions);
    }

    private long insertAgent(String name, long tenantId) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO lumina_agent (agent_name, agent_type, tenant_id, status) VALUES (?, 'assistant', ?, 1)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, name);
            ps.setLong(2, tenantId);
            return ps;
        }, keyHolder);
        return keyHolder.getKey().longValue();
    }
}
