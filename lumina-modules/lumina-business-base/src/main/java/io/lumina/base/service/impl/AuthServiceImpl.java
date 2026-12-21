package io.lumina.base.service.impl;

import io.lumina.base.api.dto.LoginDTO;
import io.lumina.base.api.vo.LoginVO;
import io.lumina.base.domain.model.Role;
import io.lumina.base.domain.model.User;
import io.lumina.base.infrastructure.entity.RoleDO;
import io.lumina.base.infrastructure.entity.UserDO;
import io.lumina.base.infrastructure.mapper.UserMapper;
import io.lumina.base.infrastructure.mapper.RoleMapper;
import io.lumina.base.infrastructure.mapper.PermissionMapper;
import io.lumina.base.service.AuthService;
import io.lumina.base.service.TenantLoginService;
import io.lumina.base.service.OnlineUserService;
import io.lumina.base.service.UserIdentityService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.R;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.util.JwtUtil;
import io.lumina.common.util.PasswordUtil;
import io.lumina.framework.cache.RedisCacheManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 认证服务实现
 *
 * @author Lumina Team
 * @since 1.0.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private final UserMapper userMapper;

    private final RoleMapper roleMapper;

    private final PermissionMapper permissionMapper;

    private final JwtUtil jwtUtil;

    private final RedisCacheManager redisCacheManager;

    private final OnlineUserService onlineUserService;

    private final UserIdentityService userIdentityService;

    private final TenantLoginService tenantLoginService;

    @Override
    public LoginVO login(LoginDTO loginDTO) {
        // 1. 识别租户：租户编码 → 访问域名 → 平台租户（默认），规则见 TenantLoginService
        Long tenantId = tenantLoginService.resolveTenant(loginDTO.getTenantCode(), loginDTO.getTenantId());
        log.info("用户登录请求: tenantId={}, username={}", tenantId, loginDTO.getUsername());

        // 2. 查询用户（支持租户隔离）
        UserDO userDO = userMapper.selectByTenantIdAndUsername(tenantId, loginDTO.getUsername());

        if (userDO == null) {
            throw new BusinessException(ErrorCode.LOGIN_FAILED);
        }

        // 3. 验证密码（使用 BCrypt 加密验证）
        if (!PasswordUtil.verify(loginDTO.getPassword(), userDO.getPassword())) {
            throw new BusinessException(ErrorCode.LOGIN_FAILED);
        }

        // 4. 检查用户状态
        if (userDO.getStatus() == 0) {
            throw new BusinessException(ErrorCode.USER_DISABLED);
        }

        // 5-11. 装载角色权限并签发 JWT（与 OAuth2 登录共用）
        return issueLogin(userDO);
    }

    @Override
    public LoginVO loginByUserId(Long userId) {
        UserDO userDO = userMapper.selectById(userId);
        if (userDO == null || userDO.getDeleted() == 1) {
            throw new BusinessException(ErrorCode.LOGIN_FAILED, "用户不存在");
        }
        if (userDO.getStatus() == 0) {
            throw new BusinessException(ErrorCode.USER_DISABLED);
        }
        return issueLogin(userDO);
    }

    /**
     * 装载角色/权限并签发 JWT（账号密码登录与 OAuth2 三方登录共用）
     *
     * <p>登录发生在身份建立之前，线程上没有租户上下文，租户行过滤器会按系统租户（0）过滤——
     * 非系统租户的用户因此查不到自己的角色，被拒以"用户没有有效的角色"。装载期间按用户所属
     * 租户过滤，结束后恢复原上下文。
     */
    private LoginVO issueLogin(UserDO userDO) {
        // 租户停用或到期后其用户不能再登录（平台租户不受约束）
        userIdentityService.requireUsableTenant(userDO.getTenantId());

        Long outerTenantId = BaseContext.getTenantId();
        BaseContext.setTenantId(userDO.getTenantId());
        try {
            return loadRolesAndIssue(userDO);
        } finally {
            BaseContext.setTenantId(outerTenantId);
        }
    }

    private LoginVO loadRolesAndIssue(UserDO userDO) {
        // 1. 转换为领域模型
        User user = toDomain(userDO);

        // 2. 加载用户角色（过滤禁用的角色）
        List<RoleDO> roleDOs = roleMapper.selectRolesByUserId(user.getUserId());
        List<Role> roles = roleDOs.stream()
                .filter(roleDO -> roleDO.getStatus() != 0)  // 过滤禁用的角色
                .map(this::toRoleDomain)
                .collect(Collectors.toList());

        if (roles.isEmpty()) {
            throw new BusinessException(ErrorCode.LOGIN_FAILED, "用户没有有效的角色");
        }

        user.setRoles(roles);

        // 3. 加载角色权限
        if (!roles.isEmpty()) {
            List<Long> roleIds = roles.stream()
                    .map(Role::getRoleId)
                    .collect(Collectors.toList());

            List<Long> permissionIds = roleMapper.selectPermissionIdsByRoleIds(roleIds);

            if (!permissionIds.isEmpty()) {
                var permissions = permissionMapper.selectPermissionsByIds(permissionIds);
                user.setPermissions(permissions.stream()
                        .map(this::toPermissionDomain)
                        .collect(Collectors.toList()));
            }
        }

        // 4. 生成 JWT Token
        Map<String, Object> claims = new HashMap<>();
        claims.put("userId", user.getUserId());
        claims.put("username", user.getUsername());
        claims.put("tenantId", user.getTenantId());
        claims.put("roles", String.join(",", user.getRoleCodes()));
        claims.put("permissions", String.join(",", user.getPermissionCodes()));

        String token = jwtUtil.generateToken(user.getUsername(), claims);

        // 5. 建立身份快照：网关与单体过滤器每个请求以它为准（角色、权限、启用状态、会话下限）
        userIdentityService.recordLogin(user.getUserId(), user.getRoleCodes(), user.getPermissionCodes());

        // 6. 记录在线用户
        onlineUserService.recordLogin(user.getUserId(), user.getUsername());

        // 7. 构建响应
        LoginVO loginVO = new LoginVO();
        loginVO.setToken(token);
        loginVO.setTokenType("Bearer");
        loginVO.setUserId(user.getUserId());
        loginVO.setUsername(user.getUsername());
        loginVO.setTenantId(user.getTenantId());
        loginVO.setNickname(user.getNickname());
        loginVO.setRoles(user.getRoleCodes().toArray(new String[0]));
        loginVO.setPermissions(user.getPermissionCodes().toArray(new String[0]));
        loginVO.setExpiration(jwtUtil.getExpiration(token).getTime());

        log.info("用户登录成功: userId={}, username={}, tenantId={}, roles={}",
                user.getUserId(), user.getUsername(), user.getTenantId(), user.getRoleCodes());

        return loginVO;
    }

    @Override
    public void logout(String token) {
        log.info("用户登出");

        if (token == null || token.isEmpty()) {
            return;
        }

        // 1. 黑名单写入（失败要报错）
        try {
            long remainingTtl = (jwtUtil.getExpiration(token).getTime() - System.currentTimeMillis()) / 1000;
            if (remainingTtl > 0) {
                redisCacheManager.addTokenToBlacklist(token, remainingTtl);
            }
        } catch (Exception e) {
            log.error("登出时 Redis 黑名单写入失败: {}", e.getMessage());
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "登出失败，请重试");
        }

        // 2. 清除在线记录（失败不影响登出）
        try {
            io.lumina.common.core.LoginUser loginUser = jwtUtil.parseTokenToLoginUser(token);
            if (loginUser != null && loginUser.getUserId() != null) {
                onlineUserService.recordLogout(loginUser.getUserId());
                log.info("清除在线记录: userId={}", loginUser.getUserId());
            }
        } catch (Exception e) {
            log.warn("清除在线记录失败（不影响登出）: {}", e.getMessage());
        }
    }

    /**
     * DO -> Domain 转换（用户）
     */
    private User toDomain(UserDO userDO) {
        User user = new User();
        BeanUtils.copyProperties(userDO, user);
        return user;
    }

    /**
     * DO -> Domain 转换（角色）
     */
    private Role toRoleDomain(RoleDO roleDO) {
        Role role = new Role();
        BeanUtils.copyProperties(roleDO, role);
        return role;
    }

    /**
     * DO -> Domain 转换（权限）
     */
    private io.lumina.base.domain.model.Permission toPermissionDomain(io.lumina.base.infrastructure.entity.PermissionDO permissionDO) {
        io.lumina.base.domain.model.Permission permission = new io.lumina.base.domain.model.Permission();
        BeanUtils.copyProperties(permissionDO, permission);
        return permission;
    }
}
