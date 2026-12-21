package io.lumina.base.service.impl;

import io.lumina.base.infrastructure.entity.TenantDO;
import io.lumina.base.infrastructure.mapper.UserIdentityMapper;
import io.lumina.base.service.TenantStateService;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentityCacheKeys;
import io.lumina.common.identity.IdentityRevocationPolicy;
import io.lumina.common.identity.IdentitySnapshotCodec;
import io.lumina.common.identity.TenantState;
import io.lumina.framework.cache.RedisCacheManager;
import io.lumina.framework.tx.AfterCommitExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 租户状态服务实现
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantStateServiceImpl implements TenantStateService {

    private final UserIdentityMapper userIdentityMapper;

    private final RedisCacheManager redisCacheManager;

    @Override
    public void refresh(Long tenantId) {
        if (isPlatform(tenantId)) {
            return;
        }
        TenantDO tenant = userIdentityMapper.selectTenantById(tenantId);
        if (tenant == null) {
            evict(tenantId);
            return;
        }
        record(tenant);
    }

    @Override
    public void refreshAfterCommit(Long tenantId) {
        AfterCommitExecutor.execute(() -> safeRefresh(tenantId));
    }

    @Override
    public void record(TenantDO tenant) {
        if (tenant == null || tenant.getTenantId() == null || isPlatform(tenant.getTenantId())) {
            return;
        }
        TenantState state = new TenantState();
        state.setTenantId(tenant.getTenantId());
        state.setEnabled(tenant.getStatus() != null && tenant.getStatus() == 1);
        state.setExpireTime(toEpochSecond(tenant.getExpireTime()));
        redisCacheManager.cacheTenantState(tenant.getTenantId(), IdentitySnapshotCodec.write(state));
        log.debug("刷新租户状态: tenantId={}, enabled={}, expireTime={}",
                tenant.getTenantId(), state.isEnabled(), state.getExpireTime());
    }

    @Override
    public void evict(Long tenantId) {
        if (isPlatform(tenantId)) {
            return;
        }
        redisCacheManager.evictTenantState(tenantId);
    }

    @Override
    public void syncAll() {
        int refreshed = 0;
        for (Long tenantId : userIdentityMapper.selectAllTenantIds()) {
            refresh(tenantId);
            refreshed++;
        }
        log.info("租户状态同步完成: count={}", refreshed);
    }

    @Override
    public TenantDO requireUsable(Long tenantId) {
        if (isPlatform(tenantId)) {
            return null;
        }
        TenantDO tenant = userIdentityMapper.selectTenantById(tenantId);
        if (tenant == null) {
            throw new BusinessException(ErrorCode.TENANT_NOT_FOUND);
        }
        if (tenant.getStatus() == null || tenant.getStatus() != 1) {
            throw new BusinessException(ErrorCode.TENANT_DISABLED);
        }
        if (isExpired(tenant.getExpireTime())) {
            throw new BusinessException(ErrorCode.TENANT_EXPIRED);
        }
        return tenant;
    }

    /**
     * 提交后的刷新失败不能影响已成功的请求：记录错误，由下次登录或重启时的全量同步兜底
     */
    private void safeRefresh(Long tenantId) {
        try {
            refresh(tenantId);
        } catch (Exception e) {
            log.error("刷新租户状态失败: tenantId={}", tenantId, e);
        }
    }

    private static boolean isPlatform(Long tenantId) {
        return tenantId == null || tenantId == IdentityRevocationPolicy.PLATFORM_TENANT_ID;
    }

    private static boolean isExpired(LocalDateTime expireTime) {
        return expireTime != null && LocalDateTime.now().isAfter(expireTime);
    }

    private static Long toEpochSecond(LocalDateTime time) {
        return time != null ? time.atZone(ZoneId.systemDefault()).toEpochSecond() : null;
    }
}
