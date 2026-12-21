package io.lumina.agent.security;

import com.jayway.jsonpath.JsonPath;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 开放协议面（/v1/**）的身份与权限接线测试
 *
 * <p>回归 v3.15 之前的缺陷：身份拦截器只注册在 {@code /api/**}，{@code /v1/**} 上的
 * OpenAI 兼容与 A2A 端点从不读取网关 / JWT 过滤器注入的身份头——所有 API Token 用户都被
 * 当作租户 0（系统租户）执行：别人看到、调用的是平台租户的 Agent，自己的 Agent 反而按名称找不到；
 * 这两个 Controller 也没有任何权限声明，直连服务端口即可匿名执行。
 *
 * <p>错误体必须是 OpenAI 风格并带真实 HTTP 状态码：标准 SDK 只认这个线格式。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OpenApiIdentityWiringTest {

    private static final long TENANT_A = 9411L;

    private static final long TENANT_B = 9412L;

    private static final long USER_A = 94101L;

    private static final long USER_B = 94102L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbcTemplate;

    private final List<Long> createdAgentIds = new ArrayList<>();

    @BeforeEach
    void seedAgentsInThreeTenants() {
        jdbcTemplate = new JdbcTemplate(dataSource);
        createdAgentIds.add(insertAgent("openapi-wiring-a", TENANT_A));
        createdAgentIds.add(insertAgent("openapi-wiring-b", TENANT_B));
        createdAgentIds.add(insertAgent("openapi-wiring-0", 0L));
    }

    @AfterEach
    void removeAgents() {
        if (!createdAgentIds.isEmpty()) {
            jdbcTemplate.update("DELETE FROM lumina_agent WHERE agent_id IN ("
                    + String.join(",", createdAgentIds.stream().map(String::valueOf).toList()) + ")");
            createdAgentIds.clear();
        }
        BaseContext.clear();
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

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, long userId, long tenantId,
                                            String permissions) {
        return request.header("X-User-Id", String.valueOf(userId))
                .header("X-Tenant-Id", String.valueOf(tenantId))
                .header("X-Permissions", permissions);
    }

    @Test
    @SuppressWarnings("unchecked")
    void modelsEndpointListsOnlyTheTokenTenantsAgents() throws Exception {
        String body = mockMvc.perform(as(get("/v1/models"), USER_A, TENANT_A, "agent:execute"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<String> ids = JsonPath.read(body, "$.data[*].id");
        assertThat(ids).contains("agent-" + createdAgentIds.get(0));
        assertThat(ids).doesNotContain("agent-" + createdAgentIds.get(1), "agent-" + createdAgentIds.get(2));
    }

    @Test
    @SuppressWarnings("unchecked")
    void a2aDiscoveryListsOnlyTheTokenTenantsAgents() throws Exception {
        String body = mockMvc.perform(as(get("/v1/a2a/agents"), USER_B, TENANT_B, "agent:execute"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<Number> agentIds = JsonPath.read(body, "$[*].agentId");
        assertThat(agentIds).extracting(Number::longValue)
                .containsExactly(createdAgentIds.get(1));
    }

    @Test
    void openApiEndpointsRejectRequestsWithoutIdentity() throws Exception {
        String[] paths = {"/v1/models", "/v1/a2a/agents"};
        for (String path : paths) {
            mockMvc.perform(get(path))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error.type").value("invalid_request_error"))
                    .andExpect(jsonPath("$.error.code").value("invalid_api_key"));
        }
    }

    @Test
    void openApiEndpointsRejectTokensWithoutExecuteScope() throws Exception {
        mockMvc.perform(as(get("/v1/models"), USER_A, TENANT_A, "knowledge:search"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.type").value("invalid_request_error"))
                .andExpect(jsonPath("$.error.code").value("permission_denied"));
        mockMvc.perform(as(post("/v1/chat/completions"), USER_A, TENANT_A, "knowledge:search")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"model\":\"x\",\"messages\":[]}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void validationErrorsUseOpenAiWireFormatWithRealHttpStatus() throws Exception {
        // 校验失败发生在进入 Controller 之前，全局处理器会回 HTTP 200 + Lumina 响应体，SDK 无法识别
        mockMvc.perform(as(post("/v1/chat/completions"), USER_A, TENANT_A, "agent:execute")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.type").value("invalid_request_error"))
                .andExpect(jsonPath("$.error.code").value("invalid_request"));
    }
}
