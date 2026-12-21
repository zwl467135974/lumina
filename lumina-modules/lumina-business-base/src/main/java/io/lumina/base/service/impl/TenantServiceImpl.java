package io.lumina.base.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.lumina.base.api.dto.tenant.CreateTenantDTO;
import io.lumina.base.api.dto.tenant.TenantQueryDTO;
import io.lumina.base.api.dto.tenant.UpdateTenantDTO;
import io.lumina.base.api.vo.tenant.TenantVO;
import io.lumina.base.config.TenantLoginProperties;
import io.lumina.base.infrastructure.entity.PermissionDO;
import io.lumina.base.domain.model.Tenant;
import io.lumina.base.infrastructure.entity.RoleDO;
import io.lumina.base.infrastructure.entity.RolePermissionDO;
import io.lumina.base.infrastructure.entity.TenantDO;
import io.lumina.base.infrastructure.entity.UserDO;
import io.lumina.base.infrastructure.mapper.PermissionMapper;
import io.lumina.base.infrastructure.mapper.RoleMapper;
import io.lumina.base.infrastructure.mapper.RolePermissionMapper;
import io.lumina.base.infrastructure.mapper.TenantMapper;
import io.lumina.base.infrastructure.mapper.UserMapper;
import io.lumina.base.service.TenantService;
import io.lumina.base.service.TenantStateService;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.core.BaseContext;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentityRevocationPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 租户服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantServiceImpl implements TenantService {

    private final TenantMapper tenantMapper;
    private final UserMapper userMapper;
    private final RoleMapper roleMapper;
    private final RolePermissionMapper rolePermissionMapper;
    private final PermissionMapper permissionMapper;

    private final TenantStateService tenantStateService;

    private final TenantLoginProperties tenantLoginProperties;

    /**
     * 租户普通用户角色的基础权限（查看 + 执行）
     *
     * <p>与 V17 种子、V61 回填保持一致；改动时三处一起改。
     */
    public static final List<String> TENANT_USER_BASIC_PERMISSIONS = List.of(
            "agent", "agent:list", "agent:execute", "agent:tasks",
            "workflow", "workflow:list",
            "knowledge", "knowledge:list", "knowledge:search",
            "prompt", "prompt:list",
            "cost", "cost:view",
            "evaluation", "evaluation:list");

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createTenant(CreateTenantDTO dto) {
        // 编码是登录标识：统一规范成大写（登录时大小写不敏感），之后不可修改
        String tenantCode = Tenant.normalizeCode(dto.getTenantCode());
        log.info("创建租户: tenantCode={}", tenantCode);

        // 1. 平台保留编码不能被占用：否则输入该编码登录到的租户会随数据变化
        if (tenantCode.equals(tenantLoginProperties.normalizedPlatformTenantCode())) {
            throw new BusinessException(ErrorCode.TENANT_CODE_INVALID, "租户编码 " + tenantCode + " 为平台保留编码");
        }

        // 2. 验证租户编码唯一性
        LambdaQueryWrapper<TenantDO> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(TenantDO::getTenantCode, tenantCode);
        if (tenantMapper.selectCount(wrapper) > 0) {
            throw new BusinessException(ErrorCode.TENANT_ALREADY_EXISTS);
        }

        TenantDO tenantDO = new TenantDO();
        BeanUtils.copyProperties(dto, tenantDO);
        tenantDO.setTenantCode(tenantCode);
        tenantDO.setStatus(1);

        tenantMapper.insert(tenantDO);
        tenantStateService.record(tenantDO);

        // 创建租户默认角色
        createDefaultRolesForTenant(tenantDO.getTenantId());

        log.info("租户创建成功: tenantId={}", tenantDO.getTenantId());
        return tenantDO.getTenantId();
    }

    /**
     * 为租户创建默认角色
     *
     * @param tenantId 租户 ID
     */
    private void createDefaultRolesForTenant(Long tenantId) {
        log.info("为租户创建默认角色: tenantId={}", tenantId);

        // 创建租户管理员角色
        RoleDO adminRole = new RoleDO();
        adminRole.setTenantId(tenantId);
        adminRole.setRoleCode("TENANT_ADMIN");
        adminRole.setRoleName("租户管理员");
        adminRole.setDescription("租户管理员，拥有租户内所有权限");
        adminRole.setSortOrder(1);
        adminRole.setStatus(1);
        roleMapper.insert(adminRole);

        // 创建租户普通用户角色
        RoleDO userRole = new RoleDO();
        userRole.setTenantId(tenantId);
        userRole.setRoleCode("TENANT_USER");
        userRole.setRoleName("租户用户");
        userRole.setDescription("租户普通用户");
        userRole.setSortOrder(2);
        userRole.setStatus(1);
        roleMapper.insert(userRole);

        // 管理员角色：所有权限
        grantPermissions(tenantId, adminRole.getRoleId(), permissionMapper.selectAllPermissions());

        // 普通用户角色：基础权限（查看 + 执行）。
        // 不授的话，权限校验（@RequirePermission）生效后该角色的用户连 Agent 列表都打不开。
        grantPermissions(tenantId, userRole.getRoleId(), permissionMapper.selectList(new LambdaQueryWrapper<PermissionDO>()
                .in(PermissionDO::getPermissionCode, TENANT_USER_BASIC_PERMISSIONS)));

        log.info("租户默认角色创建成功: tenantId={}, adminRoleId={}, userRoleId={}",
                tenantId, adminRole.getRoleId(), userRole.getRoleId());
    }

    /**
     * 为角色分配权限（权限列表为空时不处理）
     *
     * @param tenantId    租户 ID（仅用于日志）
     * @param roleId      角色 ID
     * @param permissions 权限列表
     */
    private void grantPermissions(Long tenantId, Long roleId, List<PermissionDO> permissions) {
        if (permissions == null || permissions.isEmpty()) {
            return;
        }
        List<RolePermissionDO> rpList = new ArrayList<>();
        for (PermissionDO perm : permissions) {
            RolePermissionDO rp = new RolePermissionDO();
            rp.setRoleId(roleId);
            rp.setPermissionId(perm.getPermissionId());
            rpList.add(rp);
        }
        rolePermissionMapper.insertBatch(rpList);
        log.info("为租户角色分配权限: tenantId={}, roleId={}, permissionCount={}",
                tenantId, roleId, rpList.size());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean updateTenant(UpdateTenantDTO dto) {
        TenantDO tenantDO = tenantMapper.selectById(dto.getTenantId());
        if (tenantDO == null) {
            throw new BusinessException(ErrorCode.TENANT_NOT_FOUND);
        }

        // 只更新资料字段：编码是登录标识、状态走独立接口，都不能在资料更新里被悄悄改掉
        if (dto.getTenantName() != null) {
            tenantDO.setTenantName(dto.getTenantName());
        }
        if (dto.getContact() != null) {
            tenantDO.setContact(dto.getContact());
        }
        if (dto.getPhone() != null) {
            tenantDO.setPhone(dto.getPhone());
        }
        if (dto.getEmail() != null) {
            tenantDO.setEmail(dto.getEmail());
        }
        boolean clearExpireTime = Boolean.TRUE.equals(dto.getPermanent());
        if (clearExpireTime) {
            if (dto.getExpireTime() != null) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "永久有效与过期时间不能同时设置");
            }
            tenantDO.setExpireTime(null);
        } else if (dto.getExpireTime() != null) {
            // 已过期的时间等于"立即停用"，必须走启停接口留下审计记录
            if (!dto.getExpireTime().isAfter(LocalDateTime.now())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "过期时间必须晚于当前时间");
            }
            tenantDO.setExpireTime(dto.getExpireTime());
        }

        // updateById 默认跳过 null 字段：清除过期时间必须显式 set null
        boolean updated = clearExpireTime
                ? tenantMapper.update(tenantDO, new LambdaUpdateWrapper<TenantDO>()
                        .eq(TenantDO::getTenantId, tenantDO.getTenantId())
                        .set(TenantDO::getExpireTime, null)) > 0
                : tenantMapper.updateById(tenantDO) > 0;
        if (updated) {
            tenantStateService.refreshAfterCommit(dto.getTenantId());
        }
        return updated;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean deleteTenant(Long tenantId) {
        requireManagedTenant(tenantId, "删除");

        // 检查是否有用户
        LambdaQueryWrapper<UserDO> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(UserDO::getTenantId, tenantId);
        if (userMapper.selectCount(wrapper) > 0) {
            throw new BusinessException(ErrorCode.TENANT_IN_USE);
        }

        TenantDO tenantDO = tenantMapper.selectById(tenantId);
        if (tenantDO == null) {
            throw new BusinessException(ErrorCode.TENANT_NOT_FOUND);
        }

        LambdaQueryWrapper<RoleDO> roleWrapper = new LambdaQueryWrapper<>();
        roleWrapper.eq(RoleDO::getTenantId, tenantId);
        List<RoleDO> roles = roleMapper.selectList(roleWrapper);
        for (RoleDO role : roles) {
            rolePermissionMapper.delete(new LambdaQueryWrapper<RolePermissionDO>()
                    .eq(RolePermissionDO::getRoleId, role.getRoleId()));
        }
        if (!roles.isEmpty()) {
            roleMapper.delete(roleWrapper);
        }

        boolean deleted = tenantMapper.deleteById(tenantId) > 0;
        tenantStateService.evict(tenantId);
        return deleted;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Boolean updateTenantStatus(Long tenantId, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "状态只能是 0 或 1");
        }
        requireManagedTenant(tenantId, "停用");

        TenantDO tenantDO = tenantMapper.selectById(tenantId);
        if (tenantDO == null) {
            throw new BusinessException(ErrorCode.TENANT_NOT_FOUND);
        }
        if (status.equals(tenantDO.getStatus())) {
            return true;
        }
        tenantDO.setStatus(status);
        boolean updated = tenantMapper.updateById(tenantDO) > 0;
        if (updated) {
            // 提交后刷新状态缓存：该租户全部用户的会话与 API Token 随即被拒 / 恢复
            tenantStateService.refreshAfterCommit(tenantId);
        }
        log.info("变更租户状态: tenantId={}, status={}", tenantId, status);
        return updated;
    }

    /**
     * 平台租户没有租户行，也不能被停用或删除；当前登录的租户同样不能动（否则操作者自己立即被锁在外面）
     */
    private static void requireManagedTenant(Long tenantId, String action) {
        if (tenantId == null || tenantId == IdentityRevocationPolicy.PLATFORM_TENANT_ID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "平台租户不能" + action);
        }
        if (tenantId.equals(BaseContext.getTenantId())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不能" + action + "当前登录的租户");
        }
    }

    @Override
    public TenantVO getTenantById(Long tenantId) {
        TenantDO tenantDO = tenantMapper.selectById(tenantId);
        if (tenantDO == null) {
            throw new BusinessException(ErrorCode.TENANT_NOT_FOUND);
        }

        TenantVO vo = new TenantVO();
        BeanUtils.copyProperties(tenantDO, vo);
        return vo;
    }

    @Override
    public Page<TenantVO> listTenants(TenantQueryDTO dto) {
        LambdaQueryWrapper<TenantDO> wrapper = new LambdaQueryWrapper<>();

        if (dto.getTenantCode() != null) {
            wrapper.like(TenantDO::getTenantCode, dto.getTenantCode());
        }
        if (dto.getTenantName() != null) {
            wrapper.like(TenantDO::getTenantName, dto.getTenantName());
        }
        if (dto.getStatus() != null) {
            wrapper.eq(TenantDO::getStatus, dto.getStatus());
        }

        Page<TenantDO> page = new Page<>(dto.getCurrent(), dto.getSize());
        Page<TenantDO> result = tenantMapper.selectPage(page, wrapper);

        Page<TenantVO> voPage = new Page<>();
        voPage.setCurrent(result.getCurrent());
        voPage.setSize(result.getSize());
        voPage.setTotal(result.getTotal());

        List<TenantVO> vos = result.getRecords().stream()
                .map(t -> {
                    TenantVO vo = new TenantVO();
                    BeanUtils.copyProperties(t, vo);
                    return vo;
                })
                .collect(Collectors.toList());
        voPage.setRecords(vos);

        return voPage;
    }
}
