package io.lumina.base.service.impl;

import io.lumina.base.api.dto.apitoken.CreateApiTokenDTO;
import io.lumina.base.api.vo.apitoken.ApiTokenUserVO;
import io.lumina.base.infrastructure.entity.ApiTokenDO;
import io.lumina.base.infrastructure.entity.UserDO;
import io.lumina.base.infrastructure.mapper.AgentCredentialValidationMapper;
import io.lumina.base.infrastructure.mapper.ApiTokenMapper;
import io.lumina.base.infrastructure.mapper.UserMapper;
import io.lumina.base.service.UserIdentityService;
import io.lumina.common.core.BaseContext;
import io.lumina.common.core.ErrorCode;
import io.lumina.common.exception.BusinessException;
import io.lumina.framework.cache.RedisCacheManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ApiTokenServiceImpl 的最小权限测试：Token 的 scope 不能超过属主自己的权限
 *
 * <p>回归：v3.15 之前 {@code createToken} 把 DTO 里的 scopes 原样落库、校验时原样下发——任何能建 Token 的
 * 用户都能给自己签任意 scope。当时 sk- 令牌只被 /v1/** 认可（只看 agent:execute），影响面有限；
 * MCP 服务端把 workflow:execute 等更多权限带到 sk- 面上之后，这个缺口就成了提权路径。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@ExtendWith(MockitoExtension.class)
class ApiTokenServiceImplScopeTest {

    private static final long USER_ID = 7L;

    private static final long TENANT_ID = 3L;

    private static final String CLEAR_TOKEN = "sk-abcdefghijklmnopqrstuvwxyz012345";

    @Mock
    private ApiTokenMapper apiTokenMapper;

    @Mock
    private UserMapper userMapper;

    @Mock
    private RedisCacheManager redisCacheManager;

    @Mock
    private UserIdentityService userIdentityService;

    @Mock
    private AgentCredentialValidationMapper agentCredentialValidationMapper;

    private ApiTokenServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ApiTokenServiceImpl(apiTokenMapper, userMapper, redisCacheManager,
                userIdentityService, agentCredentialValidationMapper);
        BaseContext.clear();
        BaseContext.setUserId(USER_ID);
        BaseContext.setTenantId(TENANT_ID);
        BaseContext.setRoles(new String[]{"AGENT_USER"});
    }

    @AfterEach
    void tearDown() {
        BaseContext.clear();
    }

    // ==================== 签发：逐项校验 ====================

    @Test
    void defaultScopeIsGrantedWhenTheOwnerHasIt() {
        BaseContext.setPermissions(new String[]{"agent:list", "agent:execute"});

        service.createToken(request(null));

        assertThat(insertedToken().getScopes()).isEqualTo("agent:execute");
    }

    @Test
    void scopesBeyondTheOwnersPermissionsAreRejectedAtCreation() {
        BaseContext.setPermissions(new String[]{"agent:execute"});

        assertThatThrownBy(() -> service.createToken(request("agent:execute,workflow:execute")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.API_TOKEN_SCOPE_EXCEEDS_OWNER);
        verify(apiTokenMapper, never()).insert(any(ApiTokenDO.class));
    }

    @Test
    void defaultScopeIsRejectedWhenTheOwnerCannotExecuteAgents() {
        BaseContext.setPermissions(new String[]{"agent:list"});

        assertThatThrownBy(() -> service.createToken(request(null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("agent:execute");
        verify(apiTokenMapper, never()).insert(any(ApiTokenDO.class));
    }

    @Test
    void scopesAreTrimmedAndDeduplicated() {
        BaseContext.setPermissions(new String[]{"agent:execute", "workflow:list"});

        service.createToken(request("  workflow:list , agent:execute,, agent:execute "));

        assertThat(insertedToken().getScopes()).isEqualTo("workflow:list,agent:execute");
    }

    @Test
    void ownerWildcardPermissionsCoverTheirPrefix() {
        BaseContext.setPermissions(new String[]{"agent:*"});

        service.createToken(request("agent:execute,agent:list"));

        assertThat(insertedToken().getScopes()).isEqualTo("agent:execute,agent:list");
    }

    @Test
    void superAdminMayGrantAnyScope() {
        BaseContext.setRoles(new String[]{"SUPER_ADMIN"});

        service.createToken(request("workflow:execute,system:user:list"));

        assertThat(insertedToken().getScopes()).isEqualTo("workflow:execute,system:user:list");
    }

    // ==================== 校验：与属主当前权限取交集 ====================

    @Test
    void validationNarrowsScopesToTheOwnersCurrentPermissions() {
        tokenRow("agent:execute,workflow:execute");
        ownerIsActive();
        when(userIdentityService.currentPermissions(USER_ID)).thenReturn(java.util.List.of("agent:execute"));

        ApiTokenUserVO user = service.validateToken(CLEAR_TOKEN);

        assertThat(user).isNotNull();
        assertThat(user.getScopes()).isEqualTo("agent:execute");
    }

    @Test
    void wildcardOwnerPermissionsKeepMatchingScopes() {
        tokenRow("agent:execute,agent:list,workflow:execute");
        ownerIsActive();
        when(userIdentityService.currentPermissions(USER_ID)).thenReturn(java.util.List.of("agent:*"));

        assertThat(service.validateToken(CLEAR_TOKEN).getScopes()).isEqualTo("agent:execute,agent:list");
    }

    @Test
    void legacyTokenWiderThanItsOwnerEndsUpWithNoScope() {
        // 升级前签发的 Token 可能带着超出属主权限的 scope：不能沿用，也不能整体作废——收敛为空
        tokenRow("workflow:execute");
        ownerIsActive();
        when(userIdentityService.currentPermissions(USER_ID)).thenReturn(java.util.List.of());

        assertThat(service.validateToken(CLEAR_TOKEN).getScopes()).isEmpty();
    }

    @Test
    void cacheKeepsTheRequestedScopesNotTheNarrowedOnes() {
        tokenRow("agent:execute,workflow:execute");
        ownerIsActive();
        when(userIdentityService.currentPermissions(USER_ID)).thenReturn(java.util.List.of("agent:execute"));

        service.validateToken(CLEAR_TOKEN);

        ArgumentCaptor<Object> cached = ArgumentCaptor.forClass(Object.class);
        verify(redisCacheManager).set(anyString(), cached.capture(), any());
        assertThat(((ApiTokenUserVO) cached.getValue()).getScopes())
                .as("缓存必须保存 Token 自身申请的 scope，否则属主重新获得权限后 Token 无法恢复")
                .isEqualTo("agent:execute,workflow:execute");
    }

    @Test
    void cachedTokenIsNarrowedOnEveryRequestSoRevocationIsImmediate() {
        ApiTokenUserVO cached = new ApiTokenUserVO();
        cached.setUserId(USER_ID);
        cached.setTenantId(TENANT_ID);
        cached.setScopes("agent:execute,workflow:execute");
        cached.setExpiresAt(LocalDateTime.now().plusDays(1));
        when(redisCacheManager.get(anyString())).thenReturn(cached);

        when(userIdentityService.currentPermissions(USER_ID))
                .thenReturn(java.util.List.of("agent:execute", "workflow:execute"));
        assertThat(service.validateToken(CLEAR_TOKEN).getScopes()).isEqualTo("agent:execute,workflow:execute");

        // 属主的 workflow:execute 被收回：下一次请求立即生效，不等缓存过期
        when(userIdentityService.currentPermissions(USER_ID)).thenReturn(java.util.List.of("agent:execute"));
        assertThat(service.validateToken(CLEAR_TOKEN).getScopes()).isEqualTo("agent:execute");

        assertThat(cached.getScopes()).as("缓存里的对象不能被改写").isEqualTo("agent:execute,workflow:execute");
        verify(apiTokenMapper, never()).selectValidByHash(anyString());
        verify(userMapper, never()).selectByUserId(anyLong());
    }

    @Test
    void agentCredentialsAreNotNarrowedByAnOwner() {
        when(redisCacheManager.get(anyString())).thenReturn(null);
        when(apiTokenMapper.selectValidByHash(anyString())).thenReturn(null);
        when(agentCredentialValidationMapper.selectByHash(anyString())).thenReturn(null);

        assertThat(service.validateToken("sk-agent-abcdefghijklmnopqrstuvwxyz012345")).isNull();

        verify(userIdentityService, never()).currentPermissions(anyLong());
    }

    @Test
    void wildcardMatchingFollowsPrefixSemantics() {
        assertThat(ApiTokenServiceImpl.grantsAny(java.util.List.of("agent:*"), "agent:execute")).isTrue();
        assertThat(ApiTokenServiceImpl.grantsAny(java.util.List.of("agent:*"), "agentx:execute")).isFalse();
        assertThat(ApiTokenServiceImpl.grantsAny(java.util.List.of("*"), "system:user:list")).isTrue();
        assertThat(ApiTokenServiceImpl.grantsAny(java.util.List.of("agent:list"), "agent:list")).isTrue();
        assertThat(ApiTokenServiceImpl.grantsAny(java.util.List.of("agent:list"), "agent:list:x")).isFalse();
        assertThat(ApiTokenServiceImpl.grantsAny(java.util.List.of(), "agent:list")).isFalse();
        assertThat(ApiTokenServiceImpl.grantsAny(null, "agent:list")).isFalse();
    }

    // ==================== 辅助 ====================

    private static CreateApiTokenDTO request(String scopes) {
        CreateApiTokenDTO dto = new CreateApiTokenDTO();
        dto.setName("ci");
        dto.setScopes(scopes);
        return dto;
    }

    private ApiTokenDO insertedToken() {
        ArgumentCaptor<ApiTokenDO> captor = ArgumentCaptor.forClass(ApiTokenDO.class);
        verify(apiTokenMapper).insert(captor.capture());
        return captor.getValue();
    }

    private void tokenRow(String scopes) {
        when(redisCacheManager.get(anyString())).thenReturn(null);
        ApiTokenDO row = new ApiTokenDO();
        row.setId(99L);
        row.setUserId(USER_ID);
        row.setTenantId(TENANT_ID);
        row.setScopes(scopes);
        row.setExpiresAt(LocalDateTime.now().plusDays(30));
        when(apiTokenMapper.selectValidByHash(anyString())).thenReturn(row);
    }

    private void ownerIsActive() {
        UserDO owner = new UserDO();
        owner.setUserId(USER_ID);
        owner.setUsername("alice");
        owner.setStatus(1);
        when(userMapper.selectByUserId(eq(USER_ID))).thenReturn(owner);
    }
}
