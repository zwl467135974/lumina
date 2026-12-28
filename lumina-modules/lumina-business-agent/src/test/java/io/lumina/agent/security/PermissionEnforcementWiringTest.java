package io.lumina.agent.security;

import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.sql.DataSource;

import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 权限校验在真实应用上下文里的接线测试
 *
 * <p>不走 standalone MockMvc：用应用自己的 MVC 配置（framework 的 {@code IdentityWebAutoConfiguration}）、
 * 真实的 Controller 与路径匹配，证明"拦截器注册到了 /api/**，并且真的拦住了"。
 * 单测里能验证拦截器逻辑，但验证不了注册范围——v3.6 到 v3.15 之间缺的正是这一层。
 *
 * <p>身份由请求头给出，与 Gateway / StandaloneJwtFilter 注入的一致。
 *
 * <p>不继承 {@code BaseIntegrationTest}（它是非 Web 环境，拿不到 MockMvc），单独起一个带 MVC 的上下文。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PermissionEnforcementWiringTest {

    private static final long TENANT = 9401L;

    private static final long USER = 94001L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSource dataSource;

    @AfterEach
    void tearDown() {
        BaseContext.clear();
        // 进到 Controller 的请求会留下一条"执行Agent"审计（异步落库；集成测试连的是开发库）：按本用例的租户 / 用户清掉
        new JdbcTemplate(dataSource).update("DELETE FROM lumina_audit_log WHERE tenant_id = ? AND user_id = ?", TENANT, USER);
    }

    /** 审计由异步消费者落库：等它落下来用例才结束，teardown 才清得掉 */
    private void awaitAuditRow() throws InterruptedException {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        long deadline = System.currentTimeMillis() + 3000L;
        while (System.currentTimeMillis() < deadline
                && jdbc.queryForObject("SELECT COUNT(*) FROM lumina_audit_log WHERE tenant_id = ? AND user_id = ?",
                Long.class, TENANT, USER) == 0) {
            Thread.sleep(20L);
        }
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String roles, String permissions) {
        request.header("X-User-Id", String.valueOf(USER)).header("X-Tenant-Id", String.valueOf(TENANT));
        if (roles != null) {
            request.header("X-Roles", roles);
        }
        if (permissions != null) {
            request.header("X-Permissions", permissions);
        }
        return request;
    }

    @Test
    void tenantUserIsDeniedOnPlatformLevelEndpoints() throws Exception {
        String[] paths = {
                "/api/v1/llm-providers",     // 模型供应商管理
                "/api/v1/mcp/servers",        // MCP 服务
                "/api/v1/skills",             // 技能管理
                "/api/v1/model-pricing",      // 模型定价
                "/api/v1/agents/triggers",    // 定时触发器
                "/api/v1/ab-tests",           // A/B 测试
                "/api/v1/tools/stats",        // 工具监控
                "/api/v1/agent-traces",       // 推理追踪
                "/api/v1/agents/channels"     // 入站通道管理（租户级功能，普通用户只走自助绑定）
        };
        for (String path : paths) {
            mockMvc.perform(as(get(path), "TENANT_USER", "agent:list,agent:execute"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(403));
        }
    }

    @Test
    void tenantUserCanSelfServiceBindImAccounts() throws Exception {
        // 绑定是"把自己的 IM 账号关联到自己的 Lumina 账号"，与对话入口同一权限即可
        mockMvc.perform(as(get("/api/v1/channels/bindings/options"), "TENANT_USER", "agent:list,agent:execute"))
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void tenantUserKeepsThePagesTheyHold() throws Exception {
        mockMvc.perform(as(get("/api/v1/agents"), "TENANT_USER", "agent:list,agent:execute"))
                .andExpect(jsonPath("$.code").value(200));
        // Agent 表单的工具列表：方法级已从 monitor 放宽为 agent:list
        mockMvc.perform(as(get("/api/v1/tools"), "TENANT_USER", "agent:list,agent:execute"))
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(as(get("/api/v1/prompts"), "TENANT_USER", "agent:list,prompt:list"))
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void tenantAdminCanManageTriggersAndAbTestsAfterBackfill() throws Exception {
        // V61 之后租户管理员持有这两个权限；这里直接按"持有"给头，验证注解接受的是这两个码
        mockMvc.perform(as(get("/api/v1/agents/triggers"), "TENANT_ADMIN", "agent:trigger"))
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(as(get("/api/v1/ab-tests"), "TENANT_ADMIN", "ab-test:view"))
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void apiTokenWithExecuteScopeIsNotEnoughForAgentManagement() throws Exception {
        // 执行类端点接受 agent:execute：空任务被业务校验拒绝，说明请求已经过了权限拦截、进到了 Controller
        mockMvc.perform(as(post("/api/v1/agents/1/execute"), null, "agent:execute")
                        .contentType("application/json").content("{}"))
                .andExpect(jsonPath("$.code", not(403)))
                .andExpect(jsonPath("$.code", not(200)));
        awaitAuditRow();

        // 管理类端点不接受：仍然声明的是 agent:list
        mockMvc.perform(as(get("/api/v1/agents"), null, "agent:execute"))
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    void viewerCannotWriteEvenOnPagesTheyCanOpen() throws Exception {
        // 按钮级权限：能看列表不等于能改。只持有查看权限的用户，写请求一律被拒
        String[][] writes = {
                {"POST", "/api/v1/prompts", "prompt:list"},
                {"PUT", "/api/v1/prompts/1", "prompt:list"},
                {"DELETE", "/api/v1/prompts/1", "prompt:list"},
                {"POST", "/api/v1/workflows", "workflow:list"},
                {"DELETE", "/api/v1/workflows/1", "workflow:list"},
                {"POST", "/api/v1/workflows/1/execute", "workflow:list"},
                {"DELETE", "/api/v1/knowledge/documents/x", "knowledge:list"},
                {"POST", "/api/v1/knowledge-bases", "knowledge-base:list"},
                {"DELETE", "/api/v1/evaluations/datasets/1", "evaluation:list"},
                {"DELETE", "/api/v1/evaluations/runs/1", "evaluation:list"},
                {"DELETE", "/api/v1/budget/rules/1", "budget:list"},
                {"POST", "/api/v1/ab-tests", "ab-test:view"},
                {"POST", "/api/v1/mcp/servers", "monitor:mcp"}
        };
        for (String[] write : writes) {
            mockMvc.perform(as(request(HttpMethod.valueOf(write[0]), write[1]), "TENANT_USER", write[2])
                            .contentType("application/json").content("{}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(403));
        }
    }

    @Test
    void holderOfTheWritePermissionPassesThePermissionStage() throws Exception {
        // 持有写权限：过了权限拦截，空请求体被参数校验拒绝（不是 403）
        mockMvc.perform(as(post("/api/v1/prompts"), "TENANT_ADMIN", "prompt:list,prompt:create")
                        .contentType("application/json").content("{}"))
                .andExpect(jsonPath("$.code").value(400));
        mockMvc.perform(as(get("/api/v1/base/permissions/tree"), "TENANT_ADMIN", "system:role:assign"))
                .andExpect(jsonPath("$.code").value(200));
    }

    private static MockHttpServletRequestBuilder request(HttpMethod method, String path) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(method, path);
    }

    @Test
    void menusEndpointAnswersEveryLoggedInUser() throws Exception {
        // 回归：此前标注了权限表里不存在的 system:menu:list，租户角色一律 403
        mockMvc.perform(as(get("/api/v1/base/menus"), "TENANT_USER", "agent,agent:list"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(as(get("/api/v1/base/menus"), "TENANT_USER", null))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(0));
    }
}
