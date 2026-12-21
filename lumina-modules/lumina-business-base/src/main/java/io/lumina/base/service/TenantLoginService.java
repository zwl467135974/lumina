package io.lumina.base.service;

import io.lumina.base.api.vo.LoginConfigVO;
import io.lumina.base.infrastructure.entity.TenantDO;

/**
 * 租户登录服务
 *
 * <p>把"这次登录属于哪个租户"的识别规则集中在一处：登录接口与登录页配置接口共用，
 * 识别顺序见 {@link io.lumina.base.config.TenantLoginProperties}。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface TenantLoginService {

    /**
     * 登录页配置：租户字段的呈现方式，以及按访问域名识别出的租户
     */
    LoginConfigVO loginConfig();

    /**
     * 识别登录请求所属的租户
     *
     * @param tenantCode 登录请求里的租户编码（可为空）
     * @param tenantId   登录请求里的租户 ID（兼容旧调用方，可为空）
     * @return 租户 ID（平台租户为 0）
     * @throws io.lumina.common.exception.BusinessException 租户不存在，或无法识别租户
     */
    Long resolveTenant(String tenantCode, Long tenantId);

    /**
     * 按当前请求的访问域名识别租户
     *
     * @return 识别出的租户；未启用或未匹配返回 null
     */
    TenantDO resolveFromRequest();
}
