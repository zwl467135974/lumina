package io.lumina.base.service.impl;

import io.lumina.base.api.dto.tenant.CreateTenantDTO;
import io.lumina.base.api.dto.tenant.UpdateTenantDTO;
import io.lumina.base.config.TenantLoginProperties;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.base.infrastructure.entity.PermissionDO;
import io.lumina.base.infrastructure.entity.RoleDO;
import io.lumina.base.infrastructure.entity.RolePermissionDO;
import io.lumina.base.infrastructure.entity.TenantDO;
import io.lumina.base.infrastructure.mapper.PermissionMapper;
import io.lumina.base.infrastructure.mapper.RoleMapper;
import io.lumina.base.infrastructure.mapper.RolePermissionMapper;
import io.lumina.base.infrastructure.mapper.TenantMapper;
import io.lumina.base.infrastructure.mapper.UserMapper;
import io.lumina.base.service.TenantStateService;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TenantServiceImpl 单元测试
 *
 * <p>覆盖租户编码唯一性、删除前置校验（有用户禁止删除）、默认角色的权限授予。
 *
 * @author Lumina Team
 * @since 1.1.0
 */
@ExtendWith(MockitoExtension.class)
class TenantServiceImplTest {

    @InjectMocks
    private TenantServiceImpl tenantService;

    @Mock
    private TenantMapper tenantMapper;

    @Mock
    private UserMapper userMapper;

    @Mock
    private RoleMapper roleMapper;

    @Mock
    private RolePermissionMapper rolePermissionMapper;

    @Mock
    private PermissionMapper permissionMapper;

    @Mock
    private TenantStateService tenantStateService;

    @Spy
    private TenantLoginProperties tenantLoginProperties = new TenantLoginProperties();

    @BeforeAll
    static void initTableInfo() {
        // 纯单测环境无 Spring/MyBatis 上下文：手动初始化 TableInfo，
        // 否则 LambdaQueryWrapper / LambdaUpdateWrapper 解析 TenantDO 会因缺 lambda 缓存抛异常
        // （之前 createTenantSuccess 能通过只是因为同一 JVM 里先跑过集成测试）
        com.baomidou.mybatisplus.core.MybatisConfiguration mpConfig =
                new com.baomidou.mybatisplus.core.MybatisConfiguration();
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(mpConfig, ""),
                TenantDO.class);
    }


    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    @Test
    void createTenantSuccess() {
        CreateTenantDTO dto = new CreateTenantDTO();
        dto.setTenantCode("T001");
        dto.setTenantName("测试租户");

        when(tenantMapper.selectCount(any())).thenReturn(0L);
        when(tenantMapper.insert(any(TenantDO.class))).thenAnswer(inv -> {
            ((TenantDO) inv.getArgument(0)).setTenantId(20L);
            return 1;
        });
        when(roleMapper.insert(any(io.lumina.base.infrastructure.entity.RoleDO.class))).thenReturn(1);
        when(permissionMapper.selectAllPermissions()).thenReturn(Collections.emptyList());

        Long tenantId = tenantService.createTenant(dto);
        assertThat(tenantId).isEqualTo(20L);
    }

    @Test
    void createTenantGrantsBasicPermissionsToUserRole() {
        CreateTenantDTO dto = new CreateTenantDTO();
        dto.setTenantCode("T002");
        dto.setTenantName("测试租户2");

        when(tenantMapper.selectCount(any())).thenReturn(0L);
        when(tenantMapper.insert(any(TenantDO.class))).thenReturn(1);
        AtomicLong roleIds = new AtomicLong(30L);
        when(roleMapper.insert(any(RoleDO.class))).thenAnswer(inv -> {
            ((RoleDO) inv.getArgument(0)).setRoleId(roleIds.incrementAndGet());
            return 1;
        });
        PermissionDO agentList = new PermissionDO();
        agentList.setPermissionId(78L);
        PermissionDO costView = new PermissionDO();
        costView.setPermissionId(83L);
        when(permissionMapper.selectAllPermissions()).thenReturn(List.of(agentList, costView));
        when(permissionMapper.selectList(any())).thenReturn(List.of(agentList));

        tenantService.createTenant(dto);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RolePermissionDO>> captor = ArgumentCaptor.forClass(List.class);
        verify(rolePermissionMapper, times(2)).insertBatch(captor.capture());
        List<List<RolePermissionDO>> batches = captor.getAllValues();
        // 第一批：管理员角色拿全量
        assertThat(batches.get(0))
                .extracting(RolePermissionDO::getRoleId, RolePermissionDO::getPermissionId)
                .containsExactly(tuple(31L, 78L), tuple(31L, 83L));
        // 第二批：普通用户角色只拿基础权限（V17 / V61 的同一套）
        assertThat(batches.get(1))
                .extracting(RolePermissionDO::getRoleId, RolePermissionDO::getPermissionId)
                .containsExactly(tuple(32L, 78L));
    }

    @Test
    void createTenantDuplicateThrows() {
        CreateTenantDTO dto = new CreateTenantDTO();
        dto.setTenantCode("DUP");

        when(tenantMapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> tenantService.createTenant(dto))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void updateTenantNotFoundThrows() {
        UpdateTenantDTO dto = new UpdateTenantDTO();
        dto.setTenantId(99L);

        when(tenantMapper.selectById(99L)).thenReturn(null);

        assertThatThrownBy(() -> tenantService.updateTenant(dto))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void deleteTenantInUseThrows() {
        when(userMapper.selectCount(any())).thenReturn(5L);

        assertThatThrownBy(() -> tenantService.deleteTenant(10L))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void getTenantByIdNotFoundThrows() {
        when(tenantMapper.selectById(99L)).thenReturn(null);

        assertThatThrownBy(() -> tenantService.getTenantById(99L))
                .isInstanceOf(BusinessException.class);
    }

    // ==================== 租户登录企业级 ====================

    @Test
    void tenantCodesAreNormalisedToUpperCaseAndStored() {
        BaseContext.setTenantId(0L);
        CreateTenantDTO dto = new CreateTenantDTO();
        dto.setTenantCode("  acme-corp ");
        dto.setTenantName("ACME");
        when(tenantMapper.selectCount(any())).thenReturn(0L);
        when(tenantMapper.insert(any(TenantDO.class))).thenAnswer(inv -> {
            ((TenantDO) inv.getArgument(0)).setTenantId(5L);
            return 1;
        });
        when(permissionMapper.selectAllPermissions()).thenReturn(Collections.emptyList());

        tenantService.createTenant(dto);

        ArgumentCaptor<TenantDO> captured = ArgumentCaptor.forClass(TenantDO.class);
        verify(tenantMapper).insert(captured.capture());
        // 编码是登录标识：统一大写，登录时大小写不敏感
        assertThat(captured.getValue().getTenantCode()).isEqualTo("ACME-CORP");
        assertThat(captured.getValue().getStatus()).isEqualTo(1);
        verify(tenantStateService).record(any(TenantDO.class));
    }

    @Test
    void theReservedPlatformCodeCannotBeTakenByATenant() {
        BaseContext.setTenantId(0L);
        CreateTenantDTO dto = new CreateTenantDTO();
        dto.setTenantCode("platform");
        dto.setTenantName("冒充平台");

        assertThatThrownBy(() -> tenantService.createTenant(dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.TENANT_CODE_INVALID);
        verify(tenantMapper, never()).insert(any(TenantDO.class));
    }

    @Test
    void updatingProfileCannotChangeTheCodeOrTheStatus() {
        BaseContext.setTenantId(0L);
        TenantDO tenant = managedTenant(1);
        when(tenantMapper.selectById(5L)).thenReturn(tenant);
        when(tenantMapper.updateById(any(TenantDO.class))).thenReturn(1);
        UpdateTenantDTO dto = new UpdateTenantDTO();
        dto.setTenantId(5L);
        dto.setTenantName("新名称");

        assertThat(tenantService.updateTenant(dto)).isTrue();

        assertThat(tenant.getTenantName()).isEqualTo("新名称");
        assertThat(tenant.getTenantCode()).isEqualTo("ACME");
        assertThat(tenant.getStatus()).isEqualTo(1);
        verify(tenantStateService).refreshAfterCommit(5L);
    }

    @Test
    void anExpiryInThePastIsRejectedBecauseItWouldBeAnUnauditedDisable() {
        BaseContext.setTenantId(0L);
        when(tenantMapper.selectById(5L)).thenReturn(managedTenant(1));
        UpdateTenantDTO dto = new UpdateTenantDTO();
        dto.setTenantId(5L);
        dto.setExpireTime(LocalDateTime.now().minusMinutes(5));

        assertThatThrownBy(() -> tenantService.updateTenant(dto))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.BAD_REQUEST);
        verify(tenantMapper, never()).updateById(any(TenantDO.class));
    }

    @Test
    void expiryCanBeSetAndClearedButNotBothAtOnce() {
        BaseContext.setTenantId(0L);
        TenantDO tenant = managedTenant(1);
        when(tenantMapper.selectById(5L)).thenReturn(tenant);
        when(tenantMapper.updateById(any(TenantDO.class))).thenReturn(1);
        // updateById 默认跳过 null 字段，清除过期时间必须走显式 set null 的 update
        when(tenantMapper.update(any(TenantDO.class), any())).thenReturn(1);

        UpdateTenantDTO set = new UpdateTenantDTO();
        set.setTenantId(5L);
        LocalDateTime future = LocalDateTime.now().plusDays(30);
        set.setExpireTime(future);
        tenantService.updateTenant(set);
        assertThat(tenant.getExpireTime()).isEqualTo(future);

        UpdateTenantDTO both = new UpdateTenantDTO();
        both.setTenantId(5L);
        both.setPermanent(true);
        both.setExpireTime(future.plusDays(1));
        assertThatThrownBy(() -> tenantService.updateTenant(both)).isInstanceOf(BusinessException.class);

        UpdateTenantDTO clear = new UpdateTenantDTO();
        clear.setTenantId(5L);
        clear.setPermanent(true);

        assertThat(tenantService.updateTenant(clear)).isTrue();

        assertThat(tenant.getExpireTime()).isNull();
        verify(tenantMapper).update(any(TenantDO.class), argThat(wrapper -> wrapper.getSqlSet().contains("expire_time")));
    }

    @Test
    void disablingATenantRefreshesTheAuthCacheAfterCommit() {
        BaseContext.setTenantId(0L);
        when(tenantMapper.selectById(5L)).thenReturn(managedTenant(1));
        when(tenantMapper.updateById(any(TenantDO.class))).thenReturn(1);

        assertThat(tenantService.updateTenantStatus(5L, 0)).isTrue();

        ArgumentCaptor<TenantDO> captured = ArgumentCaptor.forClass(TenantDO.class);
        verify(tenantMapper).updateById(captured.capture());
        assertThat(captured.getValue().getStatus()).isZero();
        verify(tenantStateService).refreshAfterCommit(5L);
    }

    @Test
    void repeatingTheCurrentStatusIsANoOp() {
        BaseContext.setTenantId(0L);
        when(tenantMapper.selectById(5L)).thenReturn(managedTenant(1));

        assertThat(tenantService.updateTenantStatus(5L, 1)).isTrue();

        verify(tenantMapper, never()).updateById(any(TenantDO.class));
        verify(tenantStateService, never()).refreshAfterCommit(any());
    }

    @Test
    void thePlatformTenantAndYourOwnTenantAreProtected() {
        BaseContext.setTenantId(0L);
        assertErrorCode(() -> tenantService.updateTenantStatus(0L, 0), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> tenantService.deleteTenant(0L), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> tenantService.updateTenantStatus(5L, 2), ErrorCode.BAD_REQUEST);

        BaseContext.setTenantId(5L);
        assertErrorCode(() -> tenantService.updateTenantStatus(5L, 0), ErrorCode.BAD_REQUEST);
        assertErrorCode(() -> tenantService.deleteTenant(5L), ErrorCode.BAD_REQUEST);

        verify(tenantMapper, never()).updateById(any(TenantDO.class));
        verify(tenantMapper, never()).deleteById(any(Long.class));
    }

    @Test
    void anUnknownTenantIsReportedAsMissing() {
        BaseContext.setTenantId(0L);
        when(tenantMapper.selectById(99L)).thenReturn(null);

        assertErrorCode(() -> tenantService.updateTenantStatus(99L, 0), ErrorCode.TENANT_NOT_FOUND);
    }

    private static TenantDO managedTenant(int status) {
        TenantDO tenant = new TenantDO();
        tenant.setTenantId(5L);
        tenant.setTenantCode("ACME");
        tenant.setTenantName("ACME");
        tenant.setStatus(status);
        return tenant;
    }

    private static void assertErrorCode(Runnable action, ErrorCode expected) {
        assertThatThrownBy(action::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(expected);
    }
}
