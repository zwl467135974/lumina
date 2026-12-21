package io.lumina.base.service.impl;

import io.lumina.base.api.vo.LoginConfigVO;
import io.lumina.base.config.TenantLoginProperties;
import io.lumina.base.infrastructure.entity.TenantDO;
import io.lumina.base.infrastructure.mapper.UserIdentityMapper;
import io.lumina.base.service.TenantLoginService;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.common.identity.IdentityRevocationPolicy;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Locale;

/**
 * 租户登录服务实现
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantLoginServiceImpl implements TenantLoginService {

    static final String FIELD_HIDDEN = "hidden";

    static final String FIELD_OPTIONAL = "optional";

    static final String FIELD_REQUIRED = "required";

    private final UserIdentityMapper userIdentityMapper;

    private final TenantLoginProperties properties;

    @Override
    public LoginConfigVO loginConfig() {
        LoginConfigVO vo = new LoginConfigVO();
        TenantDO resolved = resolveFromRequest();
        if (resolved != null) {
            vo.setTenantField(FIELD_HIDDEN);
            vo.setResolvedTenantCode(resolved.getTenantCode());
            vo.setResolvedTenantName(resolved.getTenantName());
            return vo;
        }
        vo.setTenantField(properties.isRequireCode() ? FIELD_REQUIRED : FIELD_OPTIONAL);
        return vo;
    }

    @Override
    public Long resolveTenant(String tenantCode, Long tenantId) {
        String code = normalizeCode(tenantCode);
        if (code != null) {
            if (code.equals(properties.normalizedPlatformTenantCode())) {
                return IdentityRevocationPolicy.PLATFORM_TENANT_ID;
            }
            TenantDO tenant = userIdentityMapper.selectTenantByCode(code);
            if (tenant == null) {
                throw new BusinessException(ErrorCode.TENANT_NOT_FOUND);
            }
            return tenant.getTenantId();
        }

        TenantDO fromHost = resolveFromRequest();
        if (fromHost != null) {
            return fromHost.getTenantId();
        }
        if (properties.isRequireCode()) {
            throw new BusinessException(ErrorCode.TENANT_NOT_IDENTIFIED);
        }
        // 兼容旧调用方：直接给出租户 ID
        if (tenantId != null) {
            return tenantId;
        }
        if (properties.isAllowPlatformLogin()) {
            return IdentityRevocationPolicy.PLATFORM_TENANT_ID;
        }
        throw new BusinessException(ErrorCode.TENANT_NOT_IDENTIFIED);
    }

    @Override
    public TenantDO resolveFromRequest() {
        if (!properties.isSubdomainEnabled()) {
            return null;
        }
        String host = currentHost();
        if (host == null) {
            return null;
        }
        String suffix = "." + properties.getBaseDomain().trim().toLowerCase(Locale.ROOT);
        if (!host.endsWith(suffix)) {
            return null;
        }
        String label = host.substring(0, host.length() - suffix.length());
        // 只识别一级子域名：a.b.app.example.com 不属于任何租户
        if (label.isEmpty() || label.contains(".")) {
            return null;
        }
        return userIdentityMapper.selectTenantByCode(label.toUpperCase(Locale.ROOT));
    }

    /**
     * 当前请求的访问域名（小写、去端口）：优先 X-Forwarded-Host（网关 / 反向代理写入），其次 Host
     */
    private String currentHost() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes servletAttributes)) {
            return null;
        }
        HttpServletRequest request = servletAttributes.getRequest();
        String host = request.getHeader("X-Forwarded-Host");
        if (!StringUtils.hasText(host)) {
            host = request.getHeader("Host");
        }
        if (!StringUtils.hasText(host)) {
            return null;
        }
        // X-Forwarded-Host 可能是逗号分隔的多级代理链，取第一跳
        String first = host.split(",")[0].trim().toLowerCase(Locale.ROOT);
        if (first.startsWith("[") ) {
            // [::1]:8080 形式的 IPv6 字面量，不会是租户子域名
            return null;
        }
        int port = first.indexOf(':');
        return port >= 0 ? first.substring(0, port) : first;
    }

    /** 去掉首尾空白并转大写；空白视为未提供 */
    static String normalizeCode(String tenantCode) {
        if (!StringUtils.hasText(tenantCode)) {
            return null;
        }
        return tenantCode.trim().toUpperCase(Locale.ROOT);
    }
}
