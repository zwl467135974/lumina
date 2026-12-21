package io.lumina.base.service.impl;

import io.lumina.base.api.vo.LoginConfigVO;
import io.lumina.base.config.TenantLoginProperties;
import io.lumina.base.infrastructure.entity.TenantDO;
import io.lumina.base.infrastructure.mapper.UserIdentityMapper;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * TenantLoginServiceImpl 单元测试
 *
 * <p>固定租户识别顺序的每一条分支：显式编码 → 访问域名 → 平台租户（默认）/ 拒绝。
 * 识别错了意味着拿 A 租户的密码去和 B 租户的用户比对，这里不允许有模糊地带。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TenantLoginServiceImplTest {

    @Mock
    private UserIdentityMapper userIdentityMapper;

    @Spy
    private TenantLoginProperties properties = new TenantLoginProperties();

    @InjectMocks
    private TenantLoginServiceImpl service;

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    // ==================== 显式编码 ====================

    @Test
    void anExplicitCodeWinsAndIsCaseInsensitive() {
        givenTenant("ACME", 7L);

        assertThat(service.resolveTenant("  acme ", 99L)).isEqualTo(7L);
    }

    @Test
    void anUnknownCodeIsRejectedBeforeAnyPasswordCheck() {
        assertThatErrorCode(() -> service.resolveTenant("NOPE", null), ErrorCode.TENANT_NOT_FOUND);
    }

    @Test
    void theReservedCodeTargetsThePlatformTenantWithoutALookup() {
        assertThat(service.resolveTenant("platform", null)).isZero();

        verify(userIdentityMapper, never()).selectTenantByCode(anyString());
    }

    // ==================== 默认与兼容 ====================

    @Test
    void withoutAnyTenantInformationThePlatformTenantIsTheDefault() {
        assertThat(service.resolveTenant(null, null)).isZero();
        assertThat(service.resolveTenant("   ", null)).isZero();
    }

    @Test
    void aLegacyCallerMayStillPassTheTenantId() {
        assertThat(service.resolveTenant(null, 5L)).isEqualTo(5L);
    }

    @Test
    void requireCodeRejectsUnidentifiedLoginsIncludingTheLegacyTenantId() {
        properties.setRequireCode(true);

        assertThatErrorCode(() -> service.resolveTenant(null, null), ErrorCode.TENANT_NOT_IDENTIFIED);
        assertThatErrorCode(() -> service.resolveTenant(null, 5L), ErrorCode.TENANT_NOT_IDENTIFIED);
    }

    @Test
    void platformLoginCanBeDisabledWhileKeepingTheTenantIdCompat() {
        properties.setAllowPlatformLogin(false);

        assertThatErrorCode(() -> service.resolveTenant(null, null), ErrorCode.TENANT_NOT_IDENTIFIED);
        assertThat(service.resolveTenant(null, 5L)).isEqualTo(5L);
    }

    // ==================== 访问域名 ====================

    @Test
    void aTenantSubdomainOfTheBaseDomainIdentifiesTheTenant() {
        properties.setBaseDomain("App.Example.com");
        givenRequestHost("X-Forwarded-Host", "acme.app.example.com");
        givenTenant("ACME", 7L);

        assertThat(service.resolveTenant(null, null)).isEqualTo(7L);
    }

    @Test
    void thePlainHostHeaderIsUsedWhenThereIsNoForwardedHost() {
        properties.setBaseDomain("app.example.com");
        givenRequestHost("Host", "acme.app.example.com:8080");
        givenTenant("ACME", 7L);

        assertThat(service.resolveTenant(null, null)).isEqualTo(7L);
    }

    @Test
    void onlyTheFirstHopOfAForwardedHostChainCounts() {
        properties.setBaseDomain("app.example.com");
        givenRequestHost("X-Forwarded-Host", "acme.app.example.com, internal-proxy");
        givenTenant("ACME", 7L);

        assertThat(service.resolveTenant(null, null)).isEqualTo(7L);
    }

    @Test
    void unrelatedOrMultiLevelHostsAreIgnored() {
        properties.setBaseDomain("app.example.com");

        givenRequestHost("X-Forwarded-Host", "app.example.com");
        assertThat(service.resolveFromRequest()).isNull();
        givenRequestHost("X-Forwarded-Host", "a.b.app.example.com");
        assertThat(service.resolveFromRequest()).isNull();
        givenRequestHost("X-Forwarded-Host", "example.com");
        assertThat(service.resolveFromRequest()).isNull();
        givenRequestHost("X-Forwarded-Host", "notapp.example.com");
        assertThat(service.resolveFromRequest()).isNull();

        verify(userIdentityMapper, never()).selectTenantByCode(anyString());
    }

    @Test
    void anUnregisteredSubdomainFallsThroughInsteadOfFailing() {
        properties.setBaseDomain("app.example.com");
        givenRequestHost("X-Forwarded-Host", "ghost.app.example.com");

        // 子域名对应的租户不存在：按"未识别"处理，落到默认规则
        assertThat(service.resolveTenant(null, null)).isZero();
    }

    @Test
    void subdomainResolutionIsOffUnlessABaseDomainIsConfigured() {
        givenRequestHost("X-Forwarded-Host", "acme.app.example.com");

        assertThat(service.resolveFromRequest()).isNull();
        verify(userIdentityMapper, never()).selectTenantByCode(anyString());
    }

    @Test
    void anExplicitCodeOverridesTheSubdomain() {
        properties.setBaseDomain("app.example.com");
        givenRequestHost("X-Forwarded-Host", "acme.app.example.com");
        givenTenant("OTHER", 9L);

        assertThat(service.resolveTenant("other", null)).isEqualTo(9L);
    }

    @Test
    void outsideAWebRequestThereIsNoHostToInspect() {
        assertThat(service.resolveFromRequest()).isNull();
    }

    // ==================== 登录页配置 ====================

    @Test
    void theTenantFieldIsHiddenWhenTheHostIdentifiesATenant() {
        properties.setBaseDomain("app.example.com");
        givenRequestHost("X-Forwarded-Host", "acme.app.example.com");
        TenantDO acme = givenTenant("ACME", 7L);

        LoginConfigVO config = service.loginConfig();

        assertThat(config.getTenantField()).isEqualTo("hidden");
        assertThat(config.getResolvedTenantCode()).isEqualTo("ACME");
        assertThat(config.getResolvedTenantName()).isEqualTo(acme.getTenantName());
    }

    @Test
    void theTenantFieldIsOptionalByDefaultAndRequiredWhenConfigured() {
        assertThat(service.loginConfig().getTenantField()).isEqualTo("optional");

        properties.setRequireCode(true);
        LoginConfigVO required = service.loginConfig();

        assertThat(required.getTenantField()).isEqualTo("required");
        assertThat(required.getResolvedTenantCode()).isNull();
    }

    // ==================== helpers ====================

    private TenantDO givenTenant(String code, long tenantId) {
        TenantDO tenant = new TenantDO();
        tenant.setTenantId(tenantId);
        tenant.setTenantCode(code);
        tenant.setTenantName("租户 " + code);
        when(userIdentityMapper.selectTenantByCode(code)).thenReturn(tenant);
        return tenant;
    }

    private static void givenRequestHost(String header, String value) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(header, value);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private static void assertThatErrorCode(Runnable action, ErrorCode expected) {
        assertThatThrownBy(action::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(expected);
    }
}
