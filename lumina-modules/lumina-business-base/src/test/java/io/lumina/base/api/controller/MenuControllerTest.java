package io.lumina.base.api.controller;

import io.lumina.base.api.vo.permission.PermissionVO;
import io.lumina.framework.web.PermissionCheckInterceptor;
import io.lumina.framework.web.TenantIsolationInterceptor;
import io.lumina.base.service.PermissionService;
import io.lumina.common.core.BaseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 菜单端点对非超级管理员的可用性测试
 *
 * <p>回归 v3.15 之前的缺陷：端点标注了 {@code system:menu:list}，而这个权限码在权限表里不存在，
 * 所有租户角色都拿到 403，侧边栏只剩仪表盘。"取自己的菜单"不该需要额外权限——方法内已按用户权限过滤。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class MenuControllerTest {

    @Mock
    private PermissionService permissionService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new MenuController(permissionService))
                .addInterceptors(new TenantIsolationInterceptor(), new PermissionCheckInterceptor())
                .build();
        when(permissionService.listAllPermissions()).thenReturn(List.of(
                menu(78L, 0L, "agent", "/agent"),
                menu(79L, 78L, "agent:list", "list"),
                menu(247L, 0L, "monitor", "/monitor")));
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static PermissionVO menu(long id, long parentId, String code, String path) {
        PermissionVO vo = new PermissionVO();
        vo.setPermissionId(id);
        vo.setParentId(parentId);
        vo.setPermissionCode(code);
        vo.setPermissionName(code);
        vo.setPermissionType(1);
        vo.setPath(path);
        vo.setVisible(1);
        vo.setStatus(1);
        return vo;
    }

    @Test
    void tenantUserGetsOnlyTheMenusTheyHoldWithoutAnyExtraPermissionCode() throws Exception {
        mockMvc.perform(get("/api/v1/base/menus")
                        .header("X-User-Id", "94001").header("X-Tenant-Id", "9401")
                        .header("X-Roles", "TENANT_USER").header("X-Permissions", "agent,agent:list"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].path").value("/agent"))
                .andExpect(jsonPath("$.data[0].children.length()").value(1))
                .andExpect(jsonPath("$.data[0].children[0].path").value("list"));
    }

    @Test
    void userWithoutAnyPermissionGetsAnEmptyMenuList() throws Exception {
        mockMvc.perform(get("/api/v1/base/menus")
                        .header("X-User-Id", "94001").header("X-Tenant-Id", "9401")
                        .header("X-Roles", "TENANT_USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void superAdminSeesEveryMenu() throws Exception {
        mockMvc.perform(get("/api/v1/base/menus")
                        .header("X-User-Id", "1").header("X-Tenant-Id", "0")
                        .header("X-Roles", "SUPER_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));
    }
}
