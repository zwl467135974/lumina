package io.lumina.base.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.lumina.base.api.dto.tenant.CreateTenantDTO;
import io.lumina.base.api.dto.tenant.TenantQueryDTO;
import io.lumina.base.api.dto.tenant.UpdateTenantDTO;
import io.lumina.base.api.vo.tenant.TenantVO;

/**
 * 租户服务
 */
public interface TenantService {
    Long createTenant(CreateTenantDTO dto);
    Boolean updateTenant(UpdateTenantDTO dto);

    /**
     * 启用 / 停用租户（独立于资料更新；停用后其全部用户的会话与 API Token 立即被拒）
     *
     * @param tenantId 租户 ID
     * @param status   目标状态（0-禁用，1-启用）
     * @return 是否更新
     */
    Boolean updateTenantStatus(Long tenantId, Integer status);
    Boolean deleteTenant(Long tenantId);
    TenantVO getTenantById(Long tenantId);
    Page<TenantVO> listTenants(TenantQueryDTO dto);
}
