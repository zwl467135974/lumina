package io.lumina.base.service.impl;

import io.lumina.base.infrastructure.entity.TenantDO;
import io.lumina.base.infrastructure.mapper.UserIdentityMapper;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentityCacheKeys;
import io.lumina.common.identity.IdentitySnapshotCodec;
import io.lumina.common.identity.IdentityRevocationPolicy;
import io.lumina.common.identity.TenantState;
import io.lumina.framework.cache.RedisCacheManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TenantStateServiceImpl 单元测试
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class TenantStateServiceImplTest {

    private static final long TENANT_ID = 5L;

    @Mock
    private UserIdentityMapper userIdentityMapper;

    @Mock
    private RedisCacheManager redisCacheManager;

    @InjectMocks
    private TenantStateServiceImpl service;

    @Test
    void refreshWritesEnabledStateAndExpiryFromTheDatabase() {
        TenantDO tenant = tenant(1, LocalDateTime.of(2030, 1, 1, 0, 0));
        when(userIdentityMapper.selectTenantById(TENANT_ID)).thenReturn(tenant);

        service.refresh(TENANT_ID);

        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(redisCacheManager).cacheTenantState(anyLong(), json.capture());
        TenantState state = IdentitySnapshotCodec.read(json.getValue(), TenantState.class);
        assertThat(state.getTenantId()).isEqualTo(TENANT_ID);
        assertThat(state.isEnabled()).isTrue();
        assertThat(state.getExpireTime())
                .isEqualTo(LocalDateTime.of(2030, 1, 1, 0, 0).atZone(ZoneId.systemDefault()).toEpochSecond());
    }

    @Test
    void refreshWritesADisabledTenantAsDisabled() {
        when(userIdentityMapper.selectTenantById(TENANT_ID)).thenReturn(tenant(0, null));

        service.refresh(TENANT_ID);

        String json = capturedJson();
        TenantState state = IdentitySnapshotCodec.read(json, TenantState.class);
        assertThat(state.isEnabled()).isFalse();
        assertThat(state.getExpireTime()).isNull();
    }

    @Test
    void refreshForAMissingTenantClearsTheCache() {
        when(userIdentityMapper.selectTenantById(TENANT_ID)).thenReturn(null);

        service.refresh(TENANT_ID);

        verify(redisCacheManager).evictTenantState(TENANT_ID);
        verify(redisCacheManager, never()).cacheTenantState(anyLong(), anyString());
    }

    @Test
    void platformTenantIsNeverCached() {
        TenantDO platform = tenant(1, null);
        platform.setTenantId(IdentityRevocationPolicy.PLATFORM_TENANT_ID);
        service.refresh(IdentityRevocationPolicy.PLATFORM_TENANT_ID);
        service.record(platform);
        service.record(null);
        service.evict(IdentityRevocationPolicy.PLATFORM_TENANT_ID);

        verifyNoTenantLookup();
        verify(redisCacheManager, never()).cacheTenantState(anyLong(), anyString());
    }

    @Test
    void requireUsableAcceptsAnActiveTenantAndSkipsThePlatformTenant() {
        TenantDO active = tenant(1, LocalDateTime.now().plusDays(1));
        when(userIdentityMapper.selectTenantById(TENANT_ID)).thenReturn(active);

        assertThat(service.requireUsable(TENANT_ID)).isSameAs(active);
        assertThat(service.requireUsable(IdentityRevocationPolicy.PLATFORM_TENANT_ID)).isNull();
    }

    @Test
    void requireUsableRejectsMissingDisabledAndExpiredTenants() {
        when(userIdentityMapper.selectTenantById(99L)).thenReturn(null);
        assertErrorCode(() -> service.requireUsable(99L), ErrorCode.TENANT_NOT_FOUND);

        when(userIdentityMapper.selectTenantById(TENANT_ID)).thenReturn(tenant(0, null));
        assertErrorCode(() -> service.requireUsable(TENANT_ID), ErrorCode.TENANT_DISABLED);

        when(userIdentityMapper.selectTenantById(TENANT_ID)).thenReturn(tenant(1, LocalDateTime.now().minusMinutes(1)));
        assertErrorCode(() -> service.requireUsable(TENANT_ID), ErrorCode.TENANT_EXPIRED);
    }

    @Test
    void syncAllRefreshesEveryTenant() {
        when(userIdentityMapper.selectAllTenantIds()).thenReturn(List.of(5L, 6L, IdentityRevocationPolicy.PLATFORM_TENANT_ID));
        when(userIdentityMapper.selectTenantById(5L)).thenReturn(tenant(1, null));
        when(userIdentityMapper.selectTenantById(6L)).thenReturn(tenant(0, null));

        service.syncAll();

        verify(redisCacheManager, times(2)).cacheTenantState(anyLong(), anyString());
        verify(userIdentityMapper, never()).selectTenantById(IdentityRevocationPolicy.PLATFORM_TENANT_ID);
    }

    @Test
    void keysMatchWhatTheAuthenticatorsRead() {
        assertThat(IdentityCacheKeys.tenantState(TENANT_ID)).isEqualTo("tenant:state:5");
    }

    private void assertErrorCode(Runnable action, ErrorCode expected) {
        assertThatThrownBy(action::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(expected);
    }

    private String capturedJson() {
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(redisCacheManager).cacheTenantState(anyLong(), json.capture());
        return json.getValue();
    }

    private void verifyNoTenantLookup() {
        verify(userIdentityMapper, never()).selectTenantById(anyLong());
    }

    private static TenantDO tenant(int status, LocalDateTime expireTime) {
        TenantDO tenant = new TenantDO();
        tenant.setTenantId(TENANT_ID);
        tenant.setTenantCode("ACME");
        tenant.setStatus(status);
        tenant.setExpireTime(expireTime);
        return tenant;
    }
}
