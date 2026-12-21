package io.lumina.agent.api.controller;

import io.lumina.agent.service.ToolApprovalService;
import io.lumina.framework.web.PermissionCheckInterceptor;
import io.lumina.framework.web.TenantIsolationInterceptor;
import io.lumina.common.core.BaseContext;
import io.lumina.framework.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 审批端点的 HTTP 接线测试：路径、登录上下文、参数
 *
 * <p>回归 v3.11 的路径缺陷：端点原先在 {@code /agents/tools/approvals}，不在 {@code /api} 前缀下，
 * 不经过初始化登录上下文的拦截器，服务层拿不到租户与用户，授权规则一律拒绝。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
class ToolApprovalControllerHttpTest {

    private static final String BASE = "/api/v1/agents/tools/approvals";

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private MockMvc mockMvc(ToolApprovalService service) {
        // 与线上一致：租户拦截器之后是权限拦截器（v3.15 起覆盖 /api/**）
        return MockMvcBuilders.standaloneSetup(new ToolApprovalController(service))
                .addInterceptors(new TenantIsolationInterceptor(), new PermissionCheckInterceptor())
                .build();
    }

    /** 带全局异常处理器：拦截器抛出的 BusinessException 会被转成统一响应体 */
    private MockMvc mockMvcWithAdvice(ToolApprovalService service) {
        return MockMvcBuilders.standaloneSetup(new ToolApprovalController(service))
                .addInterceptors(new TenantIsolationInterceptor(), new PermissionCheckInterceptor())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void endpointUnderApiPrefixInitialisesLoginContextBeforeService() throws Exception {
        ToolApprovalService service = mock(ToolApprovalService.class);
        AtomicReference<Long> seenTenant = new AtomicReference<>();
        AtomicReference<Long> seenUser = new AtomicReference<>();
        when(service.decide("appr-01", true)).thenAnswer(invocation -> {
            seenTenant.set(BaseContext.getTenantId());
            seenUser.set(BaseContext.getUserId());
            return true;
        });

        mockMvc(service).perform(post(BASE + "/appr-01")
                        .param("approved", "true")
                        .header("X-User-Id", "93011")
                        .header("X-Tenant-Id", "9301")
                        .header("X-Permissions", "agent:execute"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));

        // 服务层的租户与身份校验依赖这两项
        assertThat(seenTenant.get()).isEqualTo(9301L);
        assertThat(seenUser.get()).isEqualTo(93011L);
        assertThat(BaseContext.getTenantId()).as("请求结束后上下文已清理").isNull();
    }

    @Test
    void requestWithoutExecutePermissionIsRejectedBeforeTheService() throws Exception {
        ToolApprovalService service = mock(ToolApprovalService.class);

        mockMvcWithAdvice(service).perform(post(BASE + "/appr-03").param("approved", "true")
                        .header("X-User-Id", "93011").header("X-Tenant-Id", "9301")
                        .header("X-Permissions", "agent:list"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));

        verify(service, never()).decide(anyString(), anyBoolean());
    }

    @Test
    void legacyPathOutsideApiPrefixIsNotRouted() throws Exception {
        ToolApprovalService service = mock(ToolApprovalService.class);

        mockMvc(service).perform(post("/agents/tools/approvals/appr-01")
                        .param("approved", "true")
                        .header("X-User-Id", "93011")
                        .header("X-Tenant-Id", "9301"))
                .andExpect(status().isNotFound());

        verify(service, never()).decide(anyString(), anyBoolean());
    }

    @Test
    void approvedParamAndBodyAreMapped() throws Exception {
        ToolApprovalService service = mock(ToolApprovalService.class);
        when(service.decide("appr-02", false)).thenReturn(false);

        mockMvc(service).perform(post(BASE + "/appr-02").param("approved", "false")
                        .header("X-User-Id", "93011").header("X-Tenant-Id", "9301")
                        .header("X-Permissions", "agent:execute"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(false));

        // 缺少 approved 参数：请求不合法，服务层不被调用
        mockMvc(service).perform(post(BASE + "/appr-02")
                        .header("X-User-Id", "93011").header("X-Tenant-Id", "9301")
                        .header("X-Permissions", "agent:execute"))
                .andExpect(status().isBadRequest());

        verify(service).decide("appr-02", false);
    }
}
