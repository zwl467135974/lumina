package io.lumina.base.service.impl;

import io.lumina.base.api.dto.user.AssignRoleDTO;
import io.lumina.base.api.dto.user.ChangePasswordDTO;
import io.lumina.base.api.dto.user.CreateUserDTO;
import io.lumina.base.api.dto.user.ResetPasswordDTO;
import io.lumina.base.api.dto.user.UpdateUserDTO;
import io.lumina.base.infrastructure.entity.RoleDO;
import io.lumina.base.infrastructure.entity.UserDO;
import io.lumina.base.infrastructure.mapper.RoleMapper;
import io.lumina.base.infrastructure.mapper.UserMapper;
import io.lumina.base.infrastructure.mapper.UserRoleMapper;
import io.lumina.base.service.ApiTokenService;
import io.lumina.base.service.OnlineUserService;
import io.lumina.base.service.UserIdentityService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.util.PasswordUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * UserServiceImpl 单元测试
 *
 * <p>覆盖租户隔离、admin 保护、用户名唯一性等核心业务校验。
 *
 * @author Lumina Team
 * @since 1.1.0
 */
@ExtendWith(MockitoExtension.class)
class UserServiceImplTest {

    @InjectMocks
    private UserServiceImpl userService;

    @Mock
    private UserMapper userMapper;

    @Mock
    private RoleMapper roleMapper;

    @Mock
    private UserRoleMapper userRoleMapper;

    @Mock
    private UserIdentityService userIdentityService;

    @Mock
    private ApiTokenService apiTokenService;

    @Mock
    private OnlineUserService onlineUserService;

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    private static UserDO user(long userId, long tenantId, int status, String username) {
        UserDO user = new UserDO();
        user.setUserId(userId);
        user.setTenantId(tenantId);
        user.setUsername(username);
        user.setStatus(status);
        return user;
    }

    @Test
    void disablingAUserRevokesSessionsBeforeTheUpdateAndRefreshesAfterwards() {
        BaseContext.setTenantId(1L);
        BaseContext.setUserId(99L);
        UserDO user = user(10L, 1L, 1, "bob");
        when(userMapper.selectById(10L)).thenReturn(user);
        when(userMapper.updateById(any(UserDO.class))).thenReturn(1);
        UpdateUserDTO dto = new UpdateUserDTO();
        dto.setUserId(10L);
        dto.setStatus(0);

        assertThat(userService.updateUser(dto)).isTrue();

        // 撤销先于更新：撤销失败时数据库还没有写入停用，调用方的事务回滚后状态一致
        InOrder inOrder = inOrder(userIdentityService, userMapper);
        inOrder.verify(userIdentityService).revokeSessions(10L);
        inOrder.verify(userMapper).updateById(any(UserDO.class));
        verify(userIdentityService).refreshAfterCommit(10L);
        verify(apiTokenService).evictCachesForUser(10L);
    }

    @Test
    void revocationFailureAbortsDisabling() {
        BaseContext.setTenantId(1L);
        BaseContext.setUserId(99L);
        when(userMapper.selectById(10L)).thenReturn(user(10L, 1L, 1, "bob"));
        doThrow(new IllegalStateException("redis down")).when(userIdentityService).revokeSessions(10L);
        UpdateUserDTO dto = new UpdateUserDTO();
        dto.setUserId(10L);
        dto.setStatus(0);

        assertThatThrownBy(() -> userService.updateUser(dto)).isInstanceOf(IllegalStateException.class);

        verify(userMapper, never()).updateById(any(UserDO.class));
    }

    @Test
    void profileOnlyUpdatesDoNotTouchSessions() {
        BaseContext.setTenantId(1L);
        when(userMapper.selectById(10L)).thenReturn(user(10L, 1L, 1, "bob"));
        when(userMapper.updateById(any(UserDO.class))).thenReturn(1);
        UpdateUserDTO dto = new UpdateUserDTO();
        dto.setUserId(10L);
        dto.setNickname("新昵称");
        dto.setStatus(1);

        userService.updateUser(dto);

        verify(userIdentityService, never()).revokeSessions(any());
        verify(userIdentityService, never()).refreshAfterCommit(any());
        verify(apiTokenService, never()).evictCachesForUser(any());
    }

    @Test
    void youCannotDisableYourOwnAccount() {
        BaseContext.setTenantId(1L);
        BaseContext.setUserId(10L);
        when(userMapper.selectById(10L)).thenReturn(user(10L, 1L, 1, "bob"));
        UpdateUserDTO dto = new UpdateUserDTO();
        dto.setUserId(10L);
        dto.setStatus(0);

        assertThatThrownBy(() -> userService.updateUser(dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);

        verify(userMapper, never()).updateById(any(UserDO.class));
        verify(userIdentityService, never()).revokeSessions(any());
    }

    @Test
    void theSystemAdminCannotBeDisabled() {
        BaseContext.setTenantId(0L);
        BaseContext.setUserId(2L);
        when(userMapper.selectById(1L)).thenReturn(user(1L, 0L, 1, "admin"));
        UpdateUserDTO dto = new UpdateUserDTO();
        dto.setUserId(1L);
        dto.setStatus(0);

        assertThatThrownBy(() -> userService.updateUser(dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.USER_IS_ADMIN);
    }

    @Test
    void resettingAPasswordRevokesTheUsersSessions() {
        BaseContext.setTenantId(1L);
        when(userMapper.selectById(10L)).thenReturn(user(10L, 1L, 1, "bob"));
        when(userMapper.updateById(any(UserDO.class))).thenReturn(1);
        ResetPasswordDTO dto = new ResetPasswordDTO();
        dto.setUserId(10L);
        dto.setNewPassword("new-pass-123");
        dto.setConfirmPassword("new-pass-123");

        assertThat(userService.resetPassword(dto)).isTrue();

        verify(userIdentityService).revokeSessions(10L);
    }

    @Test
    void changingYourOwnPasswordRevokesEverySessionIncludingTheCurrentOne() {
        BaseContext.setTenantId(1L);
        BaseContext.setUserId(10L);
        UserDO user = user(10L, 1L, 1, "bob");
        user.setPassword(PasswordUtil.hash("old-pass-123"));
        when(userMapper.selectById(10L)).thenReturn(user);
        when(userMapper.updateById(any(UserDO.class))).thenReturn(1);
        ChangePasswordDTO dto = new ChangePasswordDTO();
        dto.setOldPassword("old-pass-123");
        dto.setNewPassword("new-pass-456");
        dto.setConfirmPassword("new-pass-456");

        assertThat(userService.changePassword(dto)).isTrue();

        verify(userIdentityService).revokeSessions(10L);
    }

    @Test
    void deletingAUserRevokesSessionsClearsApiTokensAndPurgesTheSnapshot() {
        BaseContext.setTenantId(1L);
        when(userMapper.selectById(10L)).thenReturn(user(10L, 1L, 1, "bob"));
        when(userMapper.deleteById(10L)).thenReturn(1);

        assertThat(userService.deleteUser(10L)).isTrue();

        InOrder inOrder = inOrder(userIdentityService, userMapper);
        inOrder.verify(userIdentityService).revokeSessions(10L);
        inOrder.verify(userMapper).deleteById(10L);
        inOrder.verify(userIdentityService).purgeAfterCommit(10L);
        verify(apiTokenService).evictCachesForUser(10L);
    }

    @Test
    void assigningRolesRefreshesTheIdentitySnapshot() {
        BaseContext.setTenantId(1L);
        when(userMapper.selectById(10L)).thenReturn(user(10L, 1L, 1, "bob"));
        RoleDO role = new RoleDO();
        role.setRoleId(3L);
        role.setTenantId(1L);
        when(roleMapper.selectById(3L)).thenReturn(role);
        AssignRoleDTO dto = new AssignRoleDTO();
        dto.setUserId(10L);
        dto.setRoleIds(java.util.List.of(3L));

        assertThat(userService.assignRoles(dto)).isTrue();

        verify(userIdentityService).refreshAfterCommit(10L);
    }

    @Test
    void createUserSuccess() {
        BaseContext.setTenantId(1L);
        CreateUserDTO dto = new CreateUserDTO();
        dto.setUsername("newuser");
        dto.setPassword("pass123");

        when(userMapper.selectByTenantIdAndUsername(1L, "newuser")).thenReturn(null);
        when(userMapper.insert(any(UserDO.class))).thenAnswer(inv -> {
            ((UserDO) inv.getArgument(0)).setUserId(100L);
            return 1;
        });

        Long userId = userService.createUser(dto);
        assertThat(userId).isEqualTo(100L);
    }

    @Test
    void createUserDuplicateThrows() {
        BaseContext.setTenantId(1L);
        CreateUserDTO dto = new CreateUserDTO();
        dto.setUsername("dup");

        when(userMapper.selectByTenantIdAndUsername(1L, "dup")).thenReturn(new UserDO());

        assertThatThrownBy(() -> userService.createUser(dto))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void updateUserCrossTenantThrows() {
        BaseContext.setTenantId(1L);
        UpdateUserDTO dto = new UpdateUserDTO();
        dto.setUserId(10L);

        UserDO user = new UserDO();
        user.setTenantId(2L);
        when(userMapper.selectById(10L)).thenReturn(user);

        assertThatThrownBy(() -> userService.updateUser(dto))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void deleteSystemAdminThrows() {
        BaseContext.setTenantId(0L);

        UserDO admin = new UserDO();
        admin.setTenantId(0L);
        admin.setUsername("admin");
        when(userMapper.selectById(1L)).thenReturn(admin);

        assertThatThrownBy(() -> userService.deleteUser(1L))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void deleteUserCrossTenantThrows() {
        BaseContext.setTenantId(1L);

        UserDO user = new UserDO();
        user.setTenantId(2L);
        when(userMapper.selectById(5L)).thenReturn(user);

        assertThatThrownBy(() -> userService.deleteUser(5L))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void resetPasswordMismatchThrows() {
        ResetPasswordDTO dto = new ResetPasswordDTO();
        dto.setNewPassword("a");
        dto.setConfirmPassword("b");

        assertThatThrownBy(() -> userService.resetPassword(dto))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void assignRolesCrossTenantRoleThrows() {
        BaseContext.setTenantId(1L);
        AssignRoleDTO dto = new AssignRoleDTO();
        dto.setUserId(10L);
        dto.setRoleIds(java.util.List.of(5L));

        UserDO user = new UserDO();
        user.setTenantId(1L);
        user.setUsername("normal");
        when(userMapper.selectById(10L)).thenReturn(user);

        RoleDO role = new RoleDO();
        role.setTenantId(2L);
        when(roleMapper.selectById(5L)).thenReturn(role);

        assertThatThrownBy(() -> userService.assignRoles(dto))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void getUserByIdNotFoundThrows() {
        when(userMapper.selectById(99L)).thenReturn(null);

        assertThatThrownBy(() -> userService.getUserById(99L))
                .isInstanceOf(BusinessException.class);
    }
}
