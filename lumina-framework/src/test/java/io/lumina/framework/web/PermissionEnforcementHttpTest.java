package io.lumina.framework.web;

import io.lumina.common.annotation.RequirePermission;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.R;
import io.lumina.framework.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 权限拦截器对 base 模块之外端点的行为测试
 *
 * <p>用与 agent 模块相同的方式（common 包的 @RequirePermission）搭三个端点，
 * 走真实的租户拦截器 + 权限拦截器，断言"注解声明的权限真的会被检查"。
 * 身份由请求头给出，与 Gateway / StandaloneJwtFilter 注入的头一致。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class PermissionEnforcementHttpTest {

    /** 模拟 agent 模块：类级别页面权限 */
    @RestController
    @RequestMapping("/api/v1/llm-providers")
    @RequirePermission("model:list")
    static class ProviderController {

        @GetMapping
        public R<String> list() {
            HANDLER_CALLS.incrementAndGet();
            return R.success("providers");
        }
    }

    /** 模拟 AgentController：类级别 agent:list，执行端点另接受 agent:execute */
    @RestController
    @RequestMapping("/api/v1/agents")
    @RequirePermission("agent:list")
    static class AgentController {

        @GetMapping
        public R<String> page() {
            HANDLER_CALLS.incrementAndGet();
            return R.success("agents");
        }

        @PostMapping("/{id}/execute")
        @RequirePermission({"agent:execute", "agent:list"})
        public R<String> execute() {
            HANDLER_CALLS.incrementAndGet();
            return R.success("done");
        }
    }

    /** 模拟 notification 模块：没有权限注解 */
    @RestController
    @RequestMapping("/api/v1/notifications")
    static class OpenController {

        @GetMapping
        public R<String> list() {
            HANDLER_CALLS.incrementAndGet();
            return R.success("notifications");
        }
    }

    private static final AtomicInteger HANDLER_CALLS = new AtomicInteger();

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        HANDLER_CALLS.set(0);
        mockMvc = MockMvcBuilders.standaloneSetup(new ProviderController(), new AgentController(), new OpenController())
                .addInterceptors(new TenantIsolationInterceptor(), new PermissionCheckInterceptor())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String roles, String permissions) {
        request.header("X-User-Id", "94001").header("X-Tenant-Id", "9401");
        if (roles != null) {
            request.header("X-Roles", roles);
        }
        if (permissions != null) {
            request.header("X-Permissions", permissions);
        }
        return request;
    }

    @Test
    void userWithoutTheDeclaredPermissionIsDeniedAndHandlerIsNotInvoked() throws Exception {
        String body = mockMvc.perform(as(get("/api/v1/llm-providers"), "TENANT_USER", "agent:list,agent:execute"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(body).contains("model:list");
        assertThat(HANDLER_CALLS.get()).isZero();
    }

    @Test
    void userHoldingTheDeclaredPermissionPasses() throws Exception {
        mockMvc.perform(as(get("/api/v1/llm-providers"), "TENANT_ADMIN", "agent:list,model:list"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("providers"));

        assertThat(HANDLER_CALLS.get()).isEqualTo(1);
    }

    @Test
    void requestWithoutAnyPermissionIsDenied() throws Exception {
        mockMvc.perform(as(get("/api/v1/llm-providers"), "TENANT_USER", null))
                .andExpect(jsonPath("$.code").value(403));

        assertThat(HANDLER_CALLS.get()).isZero();
    }

    @Test
    void requestWithoutIdentityIsRejectedAsUnauthenticated() throws Exception {
        // 绕过网关 / JWT 过滤器的直连请求没有 X-User-Id：不是"权限不足"，而是未认证
        mockMvc.perform(get("/api/v1/llm-providers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(401));

        assertThat(HANDLER_CALLS.get()).isZero();
    }

    @Test
    void superAdminBypassesTheCheck() throws Exception {
        mockMvc.perform(as(get("/api/v1/llm-providers"), "SUPER_ADMIN", null))
                .andExpect(jsonPath("$.code").value(200));

        assertThat(HANDLER_CALLS.get()).isEqualTo(1);
    }

    @Test
    void apiTokenWithExecuteScopeCanExecuteButNotManageAgents() throws Exception {
        mockMvc.perform(as(post("/api/v1/agents/7/execute"), null, "agent:execute"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("done"));

        // 仅凭执行权限不能进入按 agent:list 声明的端点
        mockMvc.perform(as(get("/api/v1/agents"), null, "agent:execute"))
                .andExpect(jsonPath("$.code").value(403));

        assertThat(HANDLER_CALLS.get()).isEqualTo(1);
    }

    @Test
    void endpointWithoutAnnotationIsUntouched() throws Exception {
        mockMvc.perform(as(get("/api/v1/notifications"), "TENANT_USER", null))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("notifications"));
    }
}
