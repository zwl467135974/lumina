package io.lumina.base.service.impl;

import io.lumina.base.api.dto.LoginDTO;
import io.lumina.base.api.vo.LoginVO;
import io.lumina.base.infrastructure.entity.RoleDO;
import io.lumina.base.infrastructure.entity.UserDO;
import io.lumina.base.infrastructure.mapper.PermissionMapper;
import io.lumina.base.infrastructure.mapper.RoleMapper;
import io.lumina.base.infrastructure.mapper.UserMapper;
import io.lumina.base.service.TenantLoginService;
import io.lumina.base.service.OnlineUserService;
import io.lumina.base.service.UserIdentityService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.util.JwtUtil;
import io.lumina.common.util.PasswordUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AuthServiceImpl 单元测试
 *
 * <p>覆盖登录认证链：用户查询、密码校验、状态检查。
 *
 * @author Lumina Team
 * @since 1.1.0
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceImplTest {

    @InjectMocks
    private AuthServiceImpl authService;

    @Mock
    private UserMapper userMapper;

    @Mock
    private RoleMapper roleMapper;

    @Mock
    private PermissionMapper permissionMapper;

    @Mock
    private JwtUtil jwtUtil;

    @Mock
    private OnlineUserService onlineUserService;

    @Mock
    private UserIdentityService userIdentityService;

    @Mock
    private TenantLoginService tenantLoginService;

    @BeforeEach
    void resolveTenantByLegacyId() {
        // 默认沿用旧行为：未给租户 ID 即平台租户；需要其它规则的测试自行覆盖
        lenient().when(tenantLoginService.resolveTenant(any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(1) != null ? invocation.getArgument(1) : 0L);
    }

    @Test
    void loginSuccess() {
        LoginDTO dto = new LoginDTO();
        dto.setTenantId(1L);
        dto.setUsername("testuser");
        dto.setPassword("pass123");

        UserDO user = new UserDO();
        user.setUserId(10L);
        user.setUsername("testuser");
        user.setTenantId(1L);
        user.setPassword(PasswordUtil.hash("pass123"));
        user.setStatus(1);
        when(userMapper.selectByTenantIdAndUsername(1L, "testuser")).thenReturn(user);

        RoleDO role = new RoleDO();
        role.setRoleId(1L);
        role.setRoleCode("USER");
        role.setRoleName("用户");
        role.setStatus(1);
        when(roleMapper.selectRolesByUserId(10L)).thenReturn(List.of(role));
        when(roleMapper.selectPermissionIdsByRoleIds(anyList())).thenReturn(Collections.emptyList());
        when(jwtUtil.generateToken(eq("testuser"), anyMap())).thenReturn("mock-token");
        when(jwtUtil.getExpiration("mock-token")).thenReturn(new Date(System.currentTimeMillis() + 7200000));

        LoginVO vo = authService.login(dto);

        assertThat(vo.getToken()).isEqualTo("mock-token");
        assertThat(vo.getUsername()).isEqualTo("testuser");
        assertThat(vo.getUserId()).isEqualTo(10L);
        assertThat(vo.getRoles()).contains("USER");
    }

    @Test
    void loginEstablishesTheIdentitySnapshotInsteadOfALegacyPermissionCache() {
        // 认证链路只读身份快照：登录必须写入它，否则网关会拒绝这个 Token（快照缺失 = 需要重新登录）
        LoginDTO dto = new LoginDTO();
        dto.setTenantId(1L);
        dto.setUsername("testuser");
        dto.setPassword("pass123");

        UserDO user = new UserDO();
        user.setUserId(10L);
        user.setUsername("testuser");
        user.setTenantId(1L);
        user.setPassword(PasswordUtil.hash("pass123"));
        user.setStatus(1);
        when(userMapper.selectByTenantIdAndUsername(1L, "testuser")).thenReturn(user);

        RoleDO role = new RoleDO();
        role.setRoleId(1L);
        role.setRoleCode("USER");
        role.setStatus(1);
        when(roleMapper.selectRolesByUserId(10L)).thenReturn(List.of(role));
        when(jwtUtil.generateToken(eq("testuser"), anyMap())).thenReturn("mock-token");
        when(jwtUtil.getExpiration("mock-token")).thenReturn(new Date(System.currentTimeMillis() + 7200000));

        authService.login(dto);

        InOrder inOrder = inOrder(userIdentityService, jwtUtil);
        inOrder.verify(userIdentityService).requireUsableTenant(1L);
        inOrder.verify(jwtUtil).generateToken(eq("testuser"), anyMap());
        inOrder.verify(userIdentityService).recordLogin(10L, List.of("USER"), List.of());
    }

    @Test
    void loginLooksTheUserUpInTheTenantResolvedFromTheCode() {
        // 登录页只传租户编码：用户查询必须落到编码对应的租户，而不是请求里任何其它租户
        when(tenantLoginService.resolveTenant("acme", null)).thenReturn(7L);
        LoginDTO dto = new LoginDTO();
        dto.setTenantCode("acme");
        dto.setUsername("bob");
        dto.setPassword("pass123");
        UserDO user = new UserDO();
        user.setUserId(12L);
        user.setUsername("bob");
        user.setTenantId(7L);
        user.setPassword(PasswordUtil.hash("pass123"));
        user.setStatus(1);
        when(userMapper.selectByTenantIdAndUsername(7L, "bob")).thenReturn(user);
        when(roleMapper.selectRolesByUserId(12L)).thenReturn(Collections.emptyList());

        assertThatThrownBy(() -> authService.login(dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.LOGIN_FAILED);
        verify(userMapper, never()).selectByTenantIdAndUsername(0L, "bob");
    }

    @Test
    void anUnknownTenantCodeIsReportedAsSuch() {
        when(tenantLoginService.resolveTenant("ghost", null))
                .thenThrow(new BusinessException(ErrorCode.TENANT_NOT_FOUND));
        LoginDTO dto = new LoginDTO();
        dto.setTenantCode("ghost");
        dto.setUsername("bob");
        dto.setPassword("pass123");

        assertThatThrownBy(() -> authService.login(dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.TENANT_NOT_FOUND);
        verify(userMapper, never()).selectByTenantIdAndUsername(any(), any());
    }

    @Test
    void loginIsRefusedWhenTheTenantIsUnusable() {
        LoginDTO dto = new LoginDTO();
        dto.setTenantId(7L);
        dto.setUsername("bob");
        dto.setPassword("pass123");

        UserDO user = new UserDO();
        user.setUserId(12L);
        user.setUsername("bob");
        user.setTenantId(7L);
        user.setPassword(PasswordUtil.hash("pass123"));
        user.setStatus(1);
        when(userMapper.selectByTenantIdAndUsername(7L, "bob")).thenReturn(user);
        doThrow(new BusinessException(ErrorCode.TENANT_DISABLED)).when(userIdentityService).requireUsableTenant(7L);

        assertThatThrownBy(() -> authService.login(dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.TENANT_DISABLED);

        verify(jwtUtil, never()).generateToken(anyString(), anyMap());
        verify(userIdentityService, never()).recordLogin(any(), any(), any());
    }

    @Test
    void loginLoadsRolesAndPermissionsUnderTheUsersOwnTenant() {
        // 登录时线程上没有租户上下文；角色/权限查询必须按用户所属租户过滤，否则非系统租户的用户查不到角色
        LoginDTO dto = new LoginDTO();
        dto.setTenantId(1L);
        dto.setUsername("tenant-user");
        dto.setPassword("pass123");

        UserDO user = new UserDO();
        user.setUserId(10L);
        user.setUsername("tenant-user");
        user.setTenantId(1L);
        user.setPassword(PasswordUtil.hash("pass123"));
        user.setStatus(1);
        when(userMapper.selectByTenantIdAndUsername(1L, "tenant-user")).thenReturn(user);

        RoleDO role = new RoleDO();
        role.setRoleId(3L);
        role.setRoleCode("TENANT_ADMIN");
        role.setStatus(1);
        List<Long> tenantsSeen = new ArrayList<>();
        when(roleMapper.selectRolesByUserId(10L)).thenAnswer(invocation -> {
            tenantsSeen.add(BaseContext.getTenantId());
            return List.of(role);
        });
        when(roleMapper.selectPermissionIdsByRoleIds(anyList())).thenAnswer(invocation -> {
            tenantsSeen.add(BaseContext.getTenantId());
            return Collections.emptyList();
        });
        when(jwtUtil.generateToken(eq("tenant-user"), anyMap())).thenReturn("mock-token");
        when(jwtUtil.getExpiration("mock-token")).thenReturn(new Date(System.currentTimeMillis() + 7200000));

        LoginVO vo = authService.login(dto);

        assertThat(tenantsSeen).containsExactly(1L, 1L);
        assertThat(vo.getTenantId()).isEqualTo(1L);
        // 装载结束后不留下租户上下文
        assertThat(BaseContext.getTenantId()).isNull();
    }

    @Test
    void loginRestoresTheTenantContextWhenLoadingFails() {
        LoginDTO dto = new LoginDTO();
        dto.setTenantId(7L);
        dto.setUsername("roleless");
        dto.setPassword("pass123");

        UserDO user = new UserDO();
        user.setUserId(11L);
        user.setUsername("roleless");
        user.setTenantId(7L);
        user.setPassword(PasswordUtil.hash("pass123"));
        user.setStatus(1);
        when(userMapper.selectByTenantIdAndUsername(7L, "roleless")).thenReturn(user);
        when(roleMapper.selectRolesByUserId(11L)).thenReturn(Collections.emptyList());

        assertThatThrownBy(() -> authService.login(dto)).isInstanceOf(BusinessException.class);
        assertThat(BaseContext.getTenantId()).isNull();
    }

    @Test
    void loginUserNotFoundThrows() {
        LoginDTO dto = new LoginDTO();
        dto.setTenantId(1L);
        dto.setUsername("ghost");
        dto.setPassword("x");

        when(userMapper.selectByTenantIdAndUsername(1L, "ghost")).thenReturn(null);

        assertThatThrownBy(() -> authService.login(dto))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void loginWrongPasswordThrows() {
        LoginDTO dto = new LoginDTO();
        dto.setTenantId(1L);
        dto.setUsername("testuser");
        dto.setPassword("wrong");

        UserDO user = new UserDO();
        user.setUserId(10L);
        user.setUsername("testuser");
        user.setPassword(PasswordUtil.hash("correct"));
        user.setStatus(1);
        when(userMapper.selectByTenantIdAndUsername(1L, "testuser")).thenReturn(user);

        assertThatThrownBy(() -> authService.login(dto))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void loginUserDisabledThrows() {
        LoginDTO dto = new LoginDTO();
        dto.setTenantId(1L);
        dto.setUsername("testuser");
        dto.setPassword("pass");

        UserDO user = new UserDO();
        user.setUserId(10L);
        user.setUsername("testuser");
        user.setPassword(PasswordUtil.hash("pass"));
        user.setStatus(0);
        when(userMapper.selectByTenantIdAndUsername(1L, "testuser")).thenReturn(user);

        assertThatThrownBy(() -> authService.login(dto))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void loginDefaultTenantWhenNull() {
        LoginDTO dto = new LoginDTO();
        dto.setTenantId(null);
        dto.setUsername("admin");
        dto.setPassword("pass");

        UserDO user = new UserDO();
        user.setUserId(1L);
        user.setUsername("admin");
        user.setTenantId(0L);
        user.setPassword(PasswordUtil.hash("pass"));
        user.setStatus(1);

        // tenantId 为 null 时默认查租户 0
        when(userMapper.selectByTenantIdAndUsername(0L, "admin")).thenReturn(user);

        RoleDO role = new RoleDO();
        role.setRoleId(1L);
        role.setRoleCode("ADMIN");
        role.setRoleName("管理员");
        role.setStatus(1);
        when(roleMapper.selectRolesByUserId(1L)).thenReturn(List.of(role));
        when(roleMapper.selectPermissionIdsByRoleIds(anyList())).thenReturn(Collections.emptyList());
        when(jwtUtil.generateToken(anyString(), anyMap())).thenReturn("token");
        when(jwtUtil.getExpiration("token")).thenReturn(new Date(System.currentTimeMillis() + 7200000));

        LoginVO vo = authService.login(dto);
        assertThat(vo.getTenantId()).isEqualTo(0L);
        // 平台租户不受租户状态约束，但仍然要建立身份快照
        verify(userIdentityService).recordLogin(eq(1L), anyList(), anyList());
    }
}
